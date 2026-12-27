import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.StringReader;
import java.io.*;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import net.minecraft.commands.CommandBox;
import net.minecraft.commands.SuggestionBox;
import net.minecraft.commands.arguments.ArgumentSignatures;
import net.minecraft.commands.arguments.item.ItemParser;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.core.*;
import net.minecraft.network.*;
import net.minecraft.network.chat.*;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.*;
import net.minecraft.network.protocol.common.custom.*;
import net.minecraft.network.protocol.configuration.*;
import net.minecraft.network.protocol.cookie.*;
import net.minecraft.network.protocol.game.*;
import net.minecraft.network.protocol.login.*;
import net.minecraft.nbt.*;
import net.minecraft.resources.*;
import net.minecraft.server.dialog.*;
import net.minecraft.server.dialog.action.Action;
import net.minecraft.server.dialog.input.*;
import net.minecraft.server.level.*;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.util.crypto.*;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.player.*;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.display.RecipeDisplayId;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.*;

/** A headless client. All state is confined to the connection's event loop. */
final class Bot extends Link {
    private static final int LOAD_TIMEOUT_TICKS = 600;
    /** Packets that show something, or keep it. They are reported with all they hold. */
    private static final Set<Class<?>> SHOWN = Set.of(
            ClientboundSetTitleTextPacket.class, ClientboundSetSubtitleTextPacket.class, ClientboundSetTitlesAnimationPacket.class,
            ClientboundClearTitlesPacket.class, ClientboundSetActionBarTextPacket.class, ClientboundTabListPacket.class,
            ClientboundSoundPacket.class, ClientboundSoundEntityPacket.class, ClientboundStopSoundPacket.class,
            ClientboundLevelParticlesPacket.class, ClientboundLevelEventPacket.class, ClientboundBossEventPacket.class,
            ClientboundSetObjectivePacket.class, ClientboundSetDisplayObjectivePacket.class, ClientboundSetScorePacket.class,
            ClientboundResetScorePacket.class, ClientboundSetPlayerTeamPacket.class, ClientboundPlayerInfoUpdatePacket.class,
            ClientboundSetTimePacket.class, ClientboundInitializeBorderPacket.class, ClientboundSetBorderSizePacket.class,
            ClientboundSetBorderLerpSizePacket.class, ClientboundSetBorderCenterPacket.class, ClientboundResourcePackPushPacket.class,
            ClientboundResourcePackPopPacket.class, ClientboundStoreCookiePacket.class, ClientboundCookieRequestPacket.class,
            ClientboundOpenSignEditorPacket.class, ClientboundOpenBookPacket.class, ClientboundMapItemDataPacket.class, ClientboundUpdateAdvancementsPacket.class,
            ClientboundTrackedWaypointPacket.class, ClientboundPostEffectsPacket.class, ClientboundAwardStatsPacket.class, ClientboundRecipeBookAddPacket.class,
            ClientboundServerLinksPacket.class, ClientboundCustomReportDetailsPacket.class, ClientboundCodeOfConductPacket.class);

    private final String name;
    /** What a mod, a proxy or an account would add; see README.md. */
    private final Map<String, String> options;
    private final CountDownLatch spawned = new CountDownLatch(1);
    private boolean quitting;

    private SessionKeys keys;
    private StreamCryptoUtils.IVPair ivs;
    private int compressionThreshold;
    private final Map<Identifier, byte[]> cookies = new HashMap<>();
    private Registries received = new Registries();
    private RegistryAccess.Frozen registries = Registries.builtIn();

    private final Map<UUID, GameProfile> players = new HashMap<>();
    private SuggestionBox commands = SuggestionBox.EMPTY;
    private MessageSignatureCache signatures = MessageSignatureCache.createDefault();
    private LastSeenMessagesTracker lastSeen = new LastSeenMessagesTracker(20);
    private int nextChatIndex;

    /** Null outside of play. */
    private World world;
    private Entities entities = new Entities();
    private ResourceKey<Level> dimension;
    private int entityId, viewDistance;
    private Window window;
    private GameType gameMode;
    private boolean instantBreak, dead;
    private PositionMoveRotation at = new PositionMoveRotation(Vec3.ZERO, Vec3.ZERO, -180, 0);
    private final Queue<PositionMoveRotation> moves = new ArrayDeque<>();
    private int ticksSinceMove, sequence;
    private Dialog dialog;
    private boolean loaded, chunksStarted;
    private int loadingTicks;
    private BlockPos breaking;
    private int breakTicks;
    private boolean skyLight;
    private Component heard;

    Bot(String host, int port, String name, Map<String, String> options) {
        super(host, port);
        this.name = name;
        this.options = options;
    }

    @Override protected ServerConnectionDetails details() {
        String token = options.get("bungee");
        return token == null ? super.details() : new ServerConnectionDetails(Accounts.bungee(host, name, token), port, QueryProperties.EMPTY);
    }

    @Override protected void opened() {
        if (options.containsKey("haproxy")) channel.pipeline().firstContext().writeAndFlush(Accounts.proxyHeader(options.get("haproxy")));
        initiateServerboundPlayConnection(details(), listener(ClientLoginPacketListener.class));
        send(new ServerboundHelloPacket(name, UUIDUtil.createOfflinePlayerUUID(name)));
        channel.eventLoop().scheduleAtFixedRate(() -> guarded(this::gameTick), 50, 50, TimeUnit.MILLISECONDS);
        Thread.ofPlatform().daemon().start(this::readCommands);
    }

    @Override protected void closed(String reason, Throwable cause) {
        Peer.emit("disconnected", "reason", quitting ? "quit" : reason, "error", cause == null ? null : Peer.causes(cause));
        done.complete(quitting ? 0 : 1);
    }

    /** Anything a packet handler throws disconnects the real client, so it does here too. */
    private void guarded(Runnable action) {
        try {
            if (channel.isOpen()) action.run();
        } catch (Exception e) {
            channel.pipeline().fireExceptionCaught(e);
        }
    }

    // Login and configuration

    @Override protected void on(Packet<?> packet) {
        switch (packet) {
            case ClientboundKeyPacket p -> exchangeKeys(p);
            case ClientboundSetupCompressionPacket p -> compressionThreshold = p.compressionThreshold();
            case ClientboundApplyOptionsPacket p -> applyOptions(p.options(), ServerboundOptionsAppliedPacket.INSTANCE);
            case ClientboundCustomQueryPacket p -> {
                String channel = p.payload().id().toString();
                byte[] answer = channel.equals("velocity:player_info") && options.containsKey("velocity") ? Accounts.velocity(name, options.get("velocity"))
                        : options.containsKey(channel) ? HexFormat.of().parseHex(options.get(channel)) : null;
                send(new ServerboundCustomQueryAnswerPacket(p.transactionId(), answer == null ? null : out -> out.writeBytes(answer)));
            }
            case ClientboundCustomPayloadPacket(BrandPayload p) -> {
                Peer.emit("brand", "text", p.brand());
                return;
            }
            case ClientboundLoginDisconnectPacket p -> disconnect(p.reason());
            case ClientboundLoginFinishedPacket p -> {
                setupInboundProtocol(ConfigurationProtocols.CLIENTBOUND, listener(ClientConfigurationPacketListener.class));
                applyOptions(p.options(), ServerboundLoginAcknowledgedPacket.INSTANCE);
                setupOutboundProtocol(ConfigurationProtocols.SERVERBOUND);
                send(new ServerboundCustomPayloadPacket(new BrandPayload("vanilla")));
                send(new ServerboundCustomPayloadPacket(ModListPayload.createClient()));
                send(new ServerboundClientInformationPacket(new ClientInformation("en_us", 12, ChatVisiblity.FULL, true, 127, HumanoidArm.RIGHT, false, true, ParticleStatus.ALL)));
                Peer.emit("logged_in", "name", p.gameProfile().name(), "uuid", p.gameProfile().id().toString(), "options", p.options());
                return;
            }
            case ClientboundSelectKnownPacks p -> send(new ServerboundSelectKnownPacks(received.select(p.knownPacks())));
            case ClientboundRegistryDataPacket p -> received.add(p);
            case ClientboundUpdateTagsPacket p when world == null -> received.add(p);
            case ClientboundCodeOfConductPacket _ -> send(ServerboundAcceptCodeOfConductPacket.INSTANCE);
            case ClientboundFinishConfigurationPacket _ -> {
                registries = received.build(registries);
                setupInboundProtocol(GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(registries)), listener(ClientGamePacketListener.class));
                send(ServerboundFinishConfigurationPacket.INSTANCE);
                setupOutboundProtocol(Peer.play(false, registries));
            }

            case ClientboundKeepAlivePacket p -> send(new ServerboundKeepAlivePacket(p.getId()));
            case ClientboundPingPacket p -> send(new ServerboundPongPacket(p.getId()));
            case ClientboundCookieRequestPacket p -> send(new ServerboundCookieResponsePacket(p.key(), cookies.get(p.key())));
            case ClientboundStoreCookiePacket p -> cookies.put(p.key(), p.payload());
            case ClientboundCommandsPacket p -> {
                commands = SuggestionBox.fromPacket(p);
                @SuppressWarnings("unchecked") var all = (CommandDispatcher<SuggestionContext>) Peer.field(commands, CommandBox.class, "dispatcher");
                Peer.emit("commands", "usage", all.getAllUsage(all.getRoot(), suggestionContext(), false));
            }
            case ClientboundCommandSuggestionsPacket p -> Peer.emit("suggestions", "start", p.start(), "length", p.length(),
                    "texts", p.suggestions().stream().map(ClientboundCommandSuggestionsPacket.Entry::text).toList(),
                    "tips", p.suggestions().stream().flatMap(e -> e.tooltip().stream()).map(Component::getString).toList());
            case ClientboundShowDialogPacket p -> {
                dialog = p.dialog().value();
                Peer.emit("dialog", "title", dialog.common().title().getString(), "inputs", dialog.common().inputs().stream().map(i -> i.key() + "=" + initial(i.control())).toList(),
                        "buttons", buttons().stream().map(b -> b.button().label().getString()).toList());
            }
            case ClientboundClearDialogPacket _ -> {
                dialog = null;
                Peer.emit("dialog_closed");
            }
            case ClientboundResourcePackPushPacket p -> {
                // Nothing is downloaded; the answers are those of a player who accepts.
                for (var action : List.of(ServerboundResourcePackPacket.Action.ACCEPTED, ServerboundResourcePackPacket.Action.DOWNLOADED, ServerboundResourcePackPacket.Action.SUCCESSFULLY_LOADED))
                    send(new ServerboundResourcePackPacket(p.id(), action));
            }
            case ClientboundDisconnectPacket p -> disconnect(p.reason());
            case ClientboundTransferPacket p -> disconnect(Component.literal("transfer to " + p.host() + ":" + p.port()));
            default -> {
                if (onPlay(packet)) return;
            }
        }
        if (SHOWN.contains(packet.getClass())) Peer.emit("shown", "type", packet.type().id().getPath(), "data", Peer.describe(packet));
        else Peer.emit("packet", "type", packet.type().id().toString());
    }

    private void exchangeKeys(ClientboundKeyPacket p) {
        if (keys != null) throw new IllegalStateException("Second key packet");
        if (p.shouldAuthenticate() && !options.containsKey("sessions")) World.warn("server wants an account check, which the bot leaves out: a real server will refuse it");
        keys = SessionKeyExchange.createClientSide(name, Peer.PROTOCOL, p.salt(), p.shouldAuthenticate()).createSessionKeys(new PublicPeerInfo(p.serverKey(), p.serverId()));
        if (p.shouldAuthenticate() && options.containsKey("sessions")) Accounts.join(options.get("sessions"), name, keys.computeKeysAuthenticationDigest());
        byte[] signature = keys.computeIntegrityDigest();
        ivs = new StreamCryptoUtils.IVGenerator(signature).generatePair();
        send(new ServerboundKeyPacket(keys.peerInfo(SessionKeyExchange.DEFAULT_CLIENT_SIDE).publicKey(), signature));
    }

    /** Incoming traffic changes before the answer is sent, outgoing traffic after it. */
    private void applyOptions(byte options, Packet<?> answer) {
        boolean encrypt = ConnectionOptionsPacket.isEncryption(options), compress = ConnectionOptionsPacket.isCompression(options);
        if (encrypt && keys == null) throw new IllegalStateException("Encryption enabled without a key exchange");
        if (encrypt) setInboundEncryptionKey(cipher(Cipher.DECRYPT_MODE, keys.inboundStreamKey(SessionKeyExchange.DEFAULT_CLIENT_SIDE), ivs.serverToClient()));
        if (compress) setupInboundCompression(compressionThreshold, false);
        send(answer);
        if (encrypt) setOutboundEncryptionKey(cipher(Cipher.ENCRYPT_MODE, keys.outboundStreamKey(SessionKeyExchange.DEFAULT_CLIENT_SIDE), ivs.clientToServer()));
        if (compress) setupOutboundCompression(compressionThreshold);
    }

    private static Cipher cipher(int mode, java.security.Key key, IvParameterSpec iv) {
        try {
            return StreamCryptoUtils.getCipher(mode, key, iv);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // Play

    /** Returns whether the packet already got its own event line. */
    private boolean onPlay(Packet<?> packet) {
        switch (packet) {
            case ClientboundLoginPacket p -> {
                entityId = p.playerId();
                viewDistance = p.chunkRadius();
                players.clear();
                signatures = MessageSignatureCache.createDefault();
                lastSeen = new LastSeenMessagesTracker(20);
                nextChatIndex = 0;
                dimension = null;
                window = new Window(registries);
                enter(p.commonPlayerSpawnInfo());
                Peer.emit("joined", "id", entityId, "dimension", dimension.identifier().toString(), "gameMode", gameMode.getName(),
                        "viewDistance", viewDistance, "simulationDistance", p.simulationDistance(), "maxPlayers", p.maxPlayers(), "hardcore", p.hardcore());
            }
            case ClientboundRespawnPacket p -> {
                enter(p.commonPlayerSpawnInfo());
                Peer.emit("respawned", "dimension", dimension.identifier().toString(), "gameMode", gameMode.getName());
            }
            case ClientboundBundlePacket p -> {
                List<String> kinds = new ArrayList<>();
                p.subPackets().forEach(part -> {
                    kinds.add(part instanceof ClientboundAddEntityPacket add ? EntityType.getKey(add.getType()).toString() : part.type().id().getPath());
                    on(part);
                });
                Peer.emit("bundle", "parts", kinds);
            }
            case ClientboundUpdateTagsPacket p -> {
                List<Registry.PendingTags<?>> pending = new ArrayList<>();
                p.tags().forEach((key, tags) -> pending.add(Registries.pending(registries, key, tags)));
                pending.forEach(Registry.PendingTags::apply);
                return false;
            }
            case ClientboundStartConfigurationPacket _ -> {
                world = null;
                received = new Registries();
                acknowledgeChat();
                setupInboundProtocol(ConfigurationProtocols.CLIENTBOUND, listener(ClientConfigurationPacketListener.class));
                send(ServerboundConfigurationAcknowledgedPacket.INSTANCE);
                setupOutboundProtocol(ConfigurationProtocols.SERVERBOUND);
                return false;
            }
            case ClientboundGameEventPacket p -> {
                if (p.getEvent() == ClientboundGameEventPacket.LEVEL_CHUNKS_LOAD_START) chunksStarted = true;
                if (p.getEvent() == ClientboundGameEventPacket.CHANGE_GAME_MODE) setGameMode(GameType.byId(Math.round(p.getParam())));
                Peer.emit("game_event", "id", Peer.field(p.getEvent(), ClientboundGameEventPacket.Type.class, "id"), "value", p.getParam());
            }
            case ClientboundPlayerAbilitiesPacket p -> {
                instantBreak = p.canInstabuild();
                Peer.emit("abilities", "invulnerable", p.isInvulnerable(), "flying", p.isFlying(), "mayFly", p.canFly(), "instantBreak", p.canInstabuild(),
                        "flySpeed", p.getFlyingSpeed(), "walkSpeed", p.getWalkingSpeed());
            }
            case ClientboundSetHealthPacket p -> {
                dead = p.getHealth() <= 0;
                Peer.emit("health", "health", p.getHealth(), "food", p.getFood(), "saturation", p.getSaturation());
            }
            case ClientboundPlayerPositionPacket p -> {
                at = PositionMoveRotation.calculateAbsolute(at, p.change(), p.relatives());
                Vec3 to = at.position();
                send(new ServerboundAcceptTeleportationPacket(p.id(), to.x, to.y, to.z, at.yRot(), at.xRot()));
                Peer.emit("teleported", "id", p.id(), "x", to.x, "y", to.y, "z", to.z, "yaw", at.yRot(), "pitch", at.xRot());
            }
            case ClientboundPlayerRotationPacket p -> {
                at = PositionMoveRotation.calculateAbsolute(at, at.withRotation(p.yRot(), p.xRot()), Relative.rotation(p.relativeY(), p.relativeX()));
                send(new ServerboundMovePlayerPacket.Rot(at.yRot(), at.xRot(), false, false));
                return false;
            }

            case ClientboundSetChunkCacheCenterPacket p -> {
                world.setCenter(p.getX(), p.getZ());
                return false;
            }
            case ClientboundSetChunkCacheRadiusPacket p -> {
                world.setViewDistance(viewDistance = p.getRadius());
                return false;
            }
            case ClientboundLevelChunkWithLightPacket p -> {
                world.load(p.x(), p.z(), p.chunkData(), p.lightData());
                Peer.emit("chunk", "x", p.x(), "z", p.z());
            }
            case ClientboundForgetLevelChunkPacket p -> {
                world.unload(p.pos());
                Peer.emit("chunk_unloaded", "x", p.pos().x(), "z", p.pos().z());
            }
            case ClientboundLightUpdatePacket p -> {
                world.light(p.x(), p.z(), p.lightData());
                return false;
            }
            case ClientboundChunksBiomesPacket p -> {
                p.chunkBiomeData().forEach(data -> world.setBiomes(data.pos(), data.getReadBuffer()));
                return false;
            }
            case ClientboundChunkBatchFinishedPacket _ -> {
                send(new ServerboundChunkBatchReceivedPacket(20));
                return false;
            }
            case ClientboundBlockUpdatePacket p -> world.setBlock(p.getPos(), p.getBlockState());
            case ClientboundSectionBlocksUpdatePacket p -> p.runUpdates((pos, state) -> world.setBlock(pos.immutable(), state));
            case ClientboundBlockEntityDataPacket p -> {
                world.setBlockEntity(p.getPos(), p.getType(), p.getTag());
                return false;
            }
            case ClientboundBlockDestructionPacket p ->
                    Peer.emit("crack", "id", p.getId(), "x", p.getPos().getX(), "y", p.getPos().getY(), "z", p.getPos().getZ(), "stage", p.getProgress());
            case ClientboundBlockChangedAckPacket p -> Peer.emit("block_ack", "sequence", p.sequence());

            case ClientboundPlayerInfoUpdatePacket p -> {
                for (var entry : p.newEntries()) {
                    players.putIfAbsent(entry.profileId(), entry.profile());
                    Peer.emit("player_listed", "uuid", entry.profileId().toString(), "name", entry.profile().name(), "properties", entry.profile().properties().size(), "gameMode", entry.gameMode().getName(), "listed", entry.listed());
                }
                return false;
            }
            case ClientboundPlayerInfoRemovePacket p -> p.profileIds().forEach(id -> {
                GameProfile profile = players.remove(id);
                Peer.emit("player_unlisted", "uuid", id.toString(), "name", profile == null ? null : profile.name());
            });
            case ClientboundAddEntityPacket p -> {
                GameProfile profile = players.get(p.getUUID());
                if (p.getId() == entityId) World.warn("entity added with the player's own id " + entityId);
                if (p.getType() == EntityTypes.PLAYER && profile == null) {
                    World.warn("client ignored player entity " + p.getId() + ": no player_info_update came first for " + p.getUUID());
                    return false;
                }
                entities.add(p, p.getType() == EntityTypes.PLAYER ? profile.name() : null);
            }
            case ClientboundRemoveEntitiesPacket p -> p.entityIds().forEach((int id) -> entities.remove(id));
            case ClientboundMoveEntityPacket p -> {
                int id = (int) Peer.field(p, ClientboundMoveEntityPacket.class, "entityId");
                var entity = entities.get(id);
                if (entity == null) return false;
                if (p.hasPosition()) entity.base.setBase(p.getPositionDelta().decode(entity.base).endPosition());
                entities.move(id, p.hasPosition() ? entity.base.getBase() : entity.at.position(),
                        p.hasRotation() ? p.getYRot() : entity.at.yRot(), p.hasRotation() ? p.getXRot() : entity.at.xRot(), p.isOnGround());
            }
            case ClientboundEntityPositionSyncPacket p -> {
                var entity = entities.get(p.id());
                if (entity == null) return false;
                entity.base.setBase(p.position().endPosition());
                entities.move(p.id(), p.position().endPosition(), p.yRot(), p.xRot(), p.onGround());
            }
            case ClientboundTeleportEntityPacket p -> {
                var entity = entities.get(p.id());
                if (entity == null) return false;
                var to = PositionMoveRotation.calculateAbsolute(entity.at, p.change(), p.relatives());
                entities.move(p.id(), to.position(), to.yRot(), to.xRot(), p.onGround());
            }
            case ClientboundSetEntityMotionPacket p -> {
                if (entities.get(p.id()) == null && p.id() != entityId) return false;
                Peer.emit("entity_velocity", "id", p.id(), "x", p.movement().x, "y", p.movement().y, "z", p.movement().z);
            }
            case ClientboundSetEntityDataPacket p -> {
                var entity = entities.get(p.id());
                if (entity == null && p.id() != entityId) return false;
                Entities.checkData(entity == null ? EntityTypes.PLAYER : entity.type, p.packedItems());
                Map<String, String> data = new LinkedHashMap<>();
                p.packedItems().forEach(item -> data.put(String.valueOf(item.id()), item.value() instanceof net.minecraft.core.particles.ParticleOptions particle
                        ? net.minecraft.core.registries.BuiltInRegistries.PARTICLE_TYPE.getKey(particle.getType()).toString() : String.valueOf(item.value())));
                Peer.emit("entity_data", "id", p.id(), "data", data);
            }

            case ClientboundUpdateMobEffectPacket p -> {
                known(p.getEntityId(), "effect");
                Peer.emit("effect", "id", p.getEntityId(), "effect", effect(p.getEffect()), "amplifier", p.getEffectAmplifier(), "ticks", p.getEffectDurationTicks());
            }
            case ClientboundRemoveMobEffectPacket p -> Peer.emit("effect_removed", "id", p.entityId(), "effect", effect(p.effect()));
            case ClientboundUpdateAttributesPacket p -> {
                known(p.getEntityId(), "attributes");
                Map<String, Object> values = new LinkedHashMap<>();
                for (var a : p.getValues()) {
                    // The sum is vanilla's own.
                    var instance = new net.minecraft.world.entity.ai.attributes.AttributeInstance(a.attribute(), _ -> { });
                    instance.setBaseValue(a.base());
                    a.modifiers().forEach(instance::addTransientModifier);
                    values.put(a.attribute().unwrapKey().orElseThrow().identifier().getPath(), instance.getValue());
                }
                Peer.emit("attributes", "id", p.getEntityId(), "values", values);
            }
            case ClientboundDamageEventPacket p -> {
                known(p.entityId(), "damage");
                Peer.emit("damaged", "id", p.entityId(), "kind", p.sourceType().unwrapKey().orElseThrow().identifier().getPath(), "cause", p.sourceCauseId(), "direct", p.sourceDirectId());
            }
            case ClientboundPlayerCombatKillPacket p -> Peer.emit("died", "id", p.playerId(), "message", p.message().getString());
            case ClientboundEntityEventPacket p -> Peer.emit("entity_event", "id", Peer.field(p, ClientboundEntityEventPacket.class, "entityId"), "what", p.getEventId());
            case ClientboundSetExperiencePacket p -> Peer.emit("experience", "level", p.getExperienceLevel(), "progress", p.getExperienceProgress());
            case ClientboundSetPassengersPacket p -> {
                known(p.getVehicle(), "passengers");
                Peer.emit("passengers", "vehicle", p.getVehicle(), "passengers", Arrays.toString(p.getPassengers()));
            }
            case ClientboundSetEntityLinkPacket p -> Peer.emit("leashed", "id", p.getSourceId(), "holder", p.getDestId());
            case ClientboundSetEquipmentPacket p -> {
                known(p.getEntity(), "equipment");
                Map<String, String> worn = new LinkedHashMap<>();
                p.getSlots().forEach(slot -> { if (!slot.getSecond().isEmpty()) worn.put(slot.getFirst().getName(), slot.getSecond().toString()); });
                Peer.emit("equipment", "id", p.getEntity(), "items", worn);
            }
            case ClientboundSetCameraPacket p -> Peer.emit("camera", "id", Peer.field(p, ClientboundSetCameraPacket.class, "cameraId"));
            case ClientboundCooldownPacket p -> Peer.emit("cooldown", "group", p.cooldownGroup().toString(), "ticks", p.duration());
            case ClientboundTakeItemEntityPacket p -> Peer.emit("taken", "item", p.itemId(), "by", p.playerId(), "count", p.amount());

            case ClientboundSystemChatPacket p -> {
                heard = p.content();
                Peer.emit("chat", "kind", p.overlay() ? "overlay" : "system", "text", p.content().getString(), "content", p.content().toString());
            }
            case ClientboundDisguisedChatPacket p -> Peer.emit("chat", "kind", "disguised", "text", p.chatType().decorate(p.message()).getString());
            case ClientboundPlayerChatPacket p -> playerChat(p);
            default -> { return window != null && window.on(packet); }
        }
        return true;
    }

    private void known(int id, String what) {
        if (id != entityId && entities.get(id) == null) World.warn(what + " of unknown entity " + id);
    }

    private static String effect(Holder<MobEffect> effect) {
        return effect.unwrapKey().orElseThrow().identifier().getPath();
    }

    private void enter(CommonPlayerSpawnInfo info) {
        if (info.dimension() != dimension) {
            dimension = info.dimension();
            var type = info.dimensionType().value();
            world = new World(registries, type.minY(), type.height(), viewDistance);
            skyLight = type.hasSkyLight();
            entities = new Entities();
        }
        setGameMode(info.gameType());
        loaded = chunksStarted = dead = false;
        loadingTicks = 0;
        breaking = null;
        moves.clear();
    }

    private void setGameMode(GameType mode) {
        gameMode = mode;
        instantBreak = mode.isCreative();
        window.setCreative(mode.isCreative());
    }

    private void playerChat(ClientboundPlayerChatPacket p) {
        if (p.globalIndex() != nextChatIndex) throw new IllegalStateException("Chat message index " + p.globalIndex() + ", expected " + nextChatIndex);
        nextChatIndex++;
        var body = p.body().unpack(signatures).orElseThrow(() -> new IllegalStateException("Chat message refers to an unknown signature"));
        MessageSignature signature = p.signature().orElse(null);
        signatures.push(body, signature);
        if (signature != null && lastSeen.addPending(signature, true) && lastSeen.offset() > 64) acknowledgeChat();
        GameProfile sender = players.get(p.sender());
        if (sender == null) World.warn("client shows an error instead of a chat message from unlisted player " + p.sender());
        Component content = p.unsignedContent().orElseGet(() -> Component.literal(body.content()));
        Peer.emit("chat", "kind", "player", "text", p.chatType().decorate(content).getString(), "sender", sender == null ? null : sender.name(), "message", body.content());
    }

    private void acknowledgeChat() {
        int offset = lastSeen.getAndClearOffset();
        if (offset > 0) send(new ServerboundChatAckPacket(offset));
    }

    private void gameTick() {
        tick();
        if (world == null) return;
        if (!loaded) finishLoading();
        if (loaded) {
            PositionMoveRotation next = moves.poll();
            if (next != null) at = next;
            // The real client repeats its position every 20 ticks even when it stands still.
            if (next != null || ++ticksSinceMove >= 20) {
                ticksSinceMove = 0;
                Vec3 to = at.position();
                BlockState below = world.state(BlockPos.containing(to.x, to.y - 0.01, to.z));
                boolean onGround = below != null && !below.isAir();
                send(next != null ? new ServerboundMovePlayerPacket.PosRot(to, at.yRot(), at.xRot(), onGround, false) : new ServerboundMovePlayerPacket.Pos(to, onGround, false));
            }
            if (breaking != null) {
                boolean finished = --breakTicks <= 0;
                if (finished) act(ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, breaking);
                send(ServerboundPunchPacket.INSTANCE);
                if (finished) breaking = null;
            }
        }
        send(ServerboundClientTickEndPacket.INSTANCE);
    }

    /** Leaves the loading screen under the real client's conditions. */
    private void finishLoading() {
        BlockPos pos = BlockPos.containing(at.position());
        boolean timedOut = ++loadingTicks >= LOAD_TIMEOUT_TICKS;
        boolean ready = world.readyAround(pos) || world.outsideHeight(pos.getY()) || gameMode == GameType.SPECTATOR || dead;
        if (loadingTicks == LOAD_TIMEOUT_TICKS && !(chunksStarted && ready))
            World.warn(chunksStarted ? "chunks around the player are missing; the client gave up waiting" : "no level_chunks_load_start game event: the client stays on the loading screen");
        if (!chunksStarted || !(ready || timedOut)) return;
        loaded = true;
        send(new ServerboundPlayerLoadedPacket());
        Vec3 to = at.position();
        Peer.emit("spawned", "id", entityId, "x", to.x, "y", to.y, "z", to.z, "yaw", at.yRot(), "pitch", at.xRot(),
                "dimension", dimension.identifier().toString(), "gameMode", gameMode.getName());
        spawned.countDown();
    }

    // Commands

    private void readCommands() {
        try (var in = new BufferedReader(new InputStreamReader(System.in))) {
            for (String line; (line = in.readLine()) != null; ) {
                String[] words = line.strip().split("\\s+", 2);
                String rest = words.length > 1 ? words[1] : "";
                switch (words[0]) {
                    case "" -> { }
                    case "wait" -> Thread.sleep(Long.parseLong(rest));
                    case "status" -> new StatusLink(host, port, false).run();
                    case "quit" -> { quit(); return; }
                    default -> {
                        spawned.await();
                        channel.eventLoop().submit(() -> execute(words[0], rest)).sync();
                    }
                }
            }
            quit();
        } catch (Exception e) {
            Peer.emit("error", "message", Peer.causes(e));
            quit();
        }
    }

    /** The buttons of the open dialog, the one Escape presses last. */
    private List<ActionButton> buttons() {
        var all = new ArrayList<ActionButton>();
        if (dialog instanceof MultiActionDialog d) {
            all.addAll(d.actions());
            d.exitAction().ifPresent(all::add);
        } else if (dialog instanceof NoticeDialog d) all.add(d.action());
        return all;
    }

    private static Tag initial(InputControl control) {
        return switch (control) {
            case BooleanInput i -> ByteTag.valueOf(i.initial());
            case NumberRangeInput i -> FloatTag.valueOf(i.rangeInfo().initial().orElse(i.rangeInfo().start()));
            case SingleOptionInput i -> StringTag.valueOf(i.initial().orElse(i.entries().getFirst()).id());
            case TextInput i -> StringTag.valueOf(i.initial());
            default -> throw new IllegalArgumentException("Unknown input " + control);
        };
    }

    /** Presses a button of the dialog with its inputs as they are, but for those in {@code changes}, a compound. */
    private void press(int button, String changes) throws Exception {
        var changed = changes.isEmpty() ? new CompoundTag() : TagParser.parseCompoundFully(changes);
        var values = new HashMap<String, Action.ValueGetter>();
        for (net.minecraft.server.dialog.Input input : dialog.common().inputs()) {
            Tag value = changed.contains(input.key()) ? changed.get(input.key()) : initial(input.control());
            values.put(input.key(), new Action.ValueGetter() {
                @Override public String asTemplateSubstitution() { return value.toString(); }
                @Override public Tag asTag() { return value; }
            });
        }
        var event = buttons().get(button).action().flatMap(a -> a.createAction(values));
        if (event.orElse(null) instanceof ClickEvent.Custom c) send(new ServerboundCustomClickActionPacket(c.id(), c.payload()));
    }

    private void quit() {
        channel.eventLoop().execute(() -> {
            quitting = true;
            channel.close();
        });
    }

    private void execute(String command, String rest) {
        try {
            String[] args = rest.split("\\s+");
            switch (command) {
                case "move" -> moves.add(new PositionMoveRotation(new Vec3(number(args[0]), number(args[1]), number(args[2])), Vec3.ZERO, (float) number(args[3]), (float) number(args[4])));
                case "chat" -> {
                    var seen = lastSeen.generateAndApplyUpdate();
                    send(new ServerboundChatPacket(rest, Instant.now(), ThreadLocalRandom.current().nextLong(), Optional.empty(), seen.update()));
                }
                case "command" -> sendCommand(rest);
                case "brand" -> send(new ServerboundCustomPayloadPacket(new BrandPayload(rest)));
                case "suggest" -> send(new ServerboundCommandSuggestionPacket(++sequence, "/" + rest));
                case "check" -> Peer.emit("checked", "line", rest, "result", commands.verifyCommand(rest, suggestionContext(), suggestionContext()).name(),
                        "why", commands.parse(rest, suggestionContext()).parseResults().getExceptions().values().stream().map(Peer::causes).toList());
                case "press" -> press(Integer.parseInt(args[0]), rest.substring(args[0].length()).strip());
                case "break" -> startBreaking(position(args), args.length > 3 ? Integer.parseInt(args[3]) : -1);
                case "place" -> {
                    Direction face = Objects.requireNonNull(Direction.byName(args[3]), "face must be up, down, north, south, east or west");
                    Vec3 point = args.length < 7 ? Vec3.atCenterOf(position(args)).relative(face, 0.5)
                            : Vec3.atLowerCornerOf(position(args)).add(number(args[4]), number(args[5]), number(args[6]));
                    var hit = new BlockHitResult(point, face, position(args), false);
                    send(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND, hit, ++sequence));
                    Peer.emit("sent", "command", "place", "sequence", sequence);
                }
                case "hold" -> {
                    window.hold(Integer.parseInt(args[0]));
                    send(new ServerboundSetCarriedItemPacket(Integer.parseInt(args[0])));
                }
                case "creative" -> {
                    int count = Integer.parseInt(args[args.length - 1]);
                    String item = rest.substring(rest.indexOf(' ') + 1, rest.lastIndexOf(' '));
                    ItemStack stack = count == 0 ? ItemStack.EMPTY : new ItemParser(registries).parse(new StringReader(item)).createItemStack(count);
                    send(new ServerboundSetCreativeModeSlotPacket(Integer.parseInt(args[0]), stack));
                }
                case "click" -> {
                    if (args.length == 3) {
                        send(window.click(Integer.parseInt(args[0]), Integer.parseInt(args[1]), args[2]));
                        break;
                    }
                    var clicked = heard.visitUnbounded((style, _) -> style.getClickEvent() instanceof ClickEvent.RunCommand c ? Optional.of(c.command()) : Optional.<String>empty(), Style.EMPTY).orElseThrow();
                    sendCommand(clicked.startsWith("/") ? clicked.substring(1) : clicked);
                }
                case "drag" -> {
                    int button = Integer.parseInt(args[0]);
                    send(window.click(-999, button << 2, "quick_craft"));
                    for (int i = 1; i < args.length; i++) send(window.click(Integer.parseInt(args[i]), button << 2 | 1, "quick_craft"));
                    send(window.click(-999, button << 2 | 2, "quick_craft"));
                }
                case "pick" -> send(window.pick(Integer.parseInt(args[0]), Integer.parseInt(args[1])));
                case "close" -> send(window.close());
                case "close_late" -> send(window.closeLate());
                case "window" -> window.report();
                case "button" -> send(window.button(Integer.parseInt(args[0])));
                case "rename" -> send(new ServerboundRenameItemPacket(rest));
                case "trade" -> send(new ServerboundSelectTradePacket(Integer.parseInt(args[0])));
                case "key" -> {
                    var action = ServerboundPlayerActionPacket.Action.valueOf(args[0].toUpperCase(Locale.ROOT));
                    if (action != ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND) window.drop(action == ServerboundPlayerActionPacket.Action.DROP_ALL_ITEMS);
                    send(new ServerboundPlayerActionPacket(action, BlockPos.ZERO, Direction.DOWN));
                }
                case "settings" -> send(new ServerboundClientInformationPacket(new ClientInformation(args[0], Integer.parseInt(args[1]), ChatVisiblity.FULL, true,
                        Integer.parseInt(args[3]), HumanoidArm.valueOf(args[2].toUpperCase(Locale.ROOT)), false, true, ParticleStatus.ALL)));
                case "touch" -> {
                    act(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, position(args));
                    act(ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, position(args));
                }
                case "swing" -> send(ServerboundPunchPacket.INSTANCE);
                case "sneak" -> send(new ServerboundPlayerInputPacket(new Input(false, false, false, false, false, args[0].equals("on"), false)));
                case "input" -> {
                    var keys = Set.of(args);
                    send(new ServerboundPlayerInputPacket(new Input(keys.contains("forward"), keys.contains("backward"), keys.contains("left"), keys.contains("right"),
                            keys.contains("jump"), keys.contains("sneak"), keys.contains("sprint"))));
                }
                case "attack" -> {
                    send(new ServerboundAttackPacket(entities.find(args[0])));
                    send(ServerboundPunchPacket.INSTANCE);
                }
                case "interact" -> send(new ServerboundInteractPacket(entities.find(args[0]), InteractionHand.MAIN_HAND, new Vec3(0, 0.5, 0), false));
                case "use" -> send(new ServerboundUseItemPacket(args[0].equals("off") ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND, ++sequence, at.yRot(), at.xRot()));
                case "release" -> send(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.RELEASE_USE_ITEM, BlockPos.ZERO, Direction.DOWN, 0));
                case "fly" -> {
                    var abilities = new Abilities();
                    abilities.flying = args[0].equals("on");
                    send(new ServerboundPlayerAbilitiesPacket(abilities));
                }
                case "vehicle" -> send(new ServerboundMoveVehiclePacket(PositionAndRotation.of(new Vec3(number(args[0]), number(args[1]), number(args[2])), 0, 0), true));
                case "respawn" -> send(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
                case "stats" -> send(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.REQUEST_STATS));
                case "sign" -> send(new ServerboundSignUpdatePacket(position(args), List.of(rest.split(" ", 4)[3].split("\\|", -1)), SignTextSlot.FRONT));
                case "book" -> send(new ServerboundEditBookPacket(Integer.parseInt(args[0]), List.of(args[1].split("\\|", -1)), args.length > 2 ? Optional.of(args[2]) : Optional.empty()));
                case "recipe" -> send(new ServerboundPlaceRecipePacket(window.id(), new RecipeDisplayId(Integer.parseInt(args[0])), args.length > 1));
                case "block" -> world.report(position(args));
                case "pick_block" -> send(new ServerboundPickItemFromBlockPacket(position(args), false));
                case "light" -> world.compareLight(skyLight);
                default -> throw new IllegalArgumentException("unknown command");
            }
        } catch (Exception e) {
            Peer.emit("error", "command", command + " " + rest, "message", Peer.causes(e));
        }
    }

    private static double number(String text) {
        return Double.parseDouble(text);
    }

    private static BlockPos position(String[] args) {
        return new BlockPos(Integer.parseInt(args[0]), Integer.parseInt(args[1]), Integer.parseInt(args[2]));
    }

    private SuggestionContext suggestionContext() {
        return (SuggestionContext) Proxy.newProxyInstance(Bot.class.getClassLoader(), new Class<?>[] {SuggestionContext.class}, (_, method, _) ->
                method.getReturnType() == PermissionSet.class ? PermissionSet.ALL_PERMISSIONS
                        : method.getReturnType() == boolean.class ? (Object) true
                        : method.getReturnType().isInstance(registries) ? registries
                        : method.getReturnType().isAssignableFrom(Set.class) ? Set.of() : null);
    }

    /** Commands with a message argument go out as chat_command_signed, even though there is nothing to sign with. */
    private void sendCommand(String command) {
        if (commands.parse(command, suggestionContext()).signables().arguments().isEmpty()) {
            send(new ServerboundChatCommandPacket(command));
            return;
        }
        var seen = lastSeen.generateAndApplyUpdate();
        send(new ServerboundChatCommandSignedPacket(command, Instant.now(), ThreadLocalRandom.current().nextLong(), ArgumentSignatures.EMPTY, seen.update()));
    }

    /** Without a number of ticks it assumes bare hands: slow with a tool, but never faster than a server allows. */
    private void startBreaking(BlockPos pos, int ticks) {
        BlockState state = Objects.requireNonNull(world.state(pos), "block is not loaded");
        float hardness = state.getDestroySpeed(EmptyBlockGetter.INSTANCE, pos);
        breakTicks = (int) Math.ceil(hardness * (state.requiresCorrectToolForDrops() ? 100 : 30));
        if (ticks >= 0) breakTicks = ticks;
        breaking = instantBreak || breakTicks == 0 ? null : pos;
        if (hardness < 0) breakTicks = Integer.MAX_VALUE;
        act(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, pos);
        send(ServerboundPunchPacket.INSTANCE);
    }

    private void act(ServerboundPlayerActionPacket.Action action, BlockPos pos) {
        send(new ServerboundPlayerActionPacket(action, pos, Direction.UP, ++sequence));
        Peer.emit("sent", "command", "break", "action", action.name().toLowerCase(Locale.ROOT), "sequence", sequence);
    }
}
