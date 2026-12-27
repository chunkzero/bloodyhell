# Everything Minestom has

Taken from the source of [Minestom](https://github.com/Minestom/Minestom) at `c811ef8` (2026-12-17, Minecraft 26.4.1): 118,000 lines, 27,700 of them generated, 278 test classes.

**Stage** says when a new server needs it: **1** to stand in a world with someone, **2** to make a real game, **3** for parity.
**✅** marks what works here for both editions and is tested with the clients in `test/`. A row stays unmarked while any part of it is missing.
**➖** marks what this library does another way or leaves out, with the reason in its row.
**Bedrock** is my expectation from general knowledge, not tested: **same** (the idea carries over), **differs** (possible, done another way), **none** (the client has nothing like it).

## 1. Server and process

| Feature | What it does | Stage | Bedrock |
|---|---|---|---|
| ✅ Server process | Everything hangs off one object: managers, registries, ticker, start and stop. Several can exist in one program | 1 | same |
| ✅ Tick loop | 20 ticks a second (configurable), catch-up limit | 1 | same |
| ➖ Threaded ticking | One thread ticks everything: 100 players take a small part of a tick, and work without the server, such as making chunks, goes to `std.tasks` | 2 | same |
| ➖ Acquirable | Only needed with threaded ticking | 2 | same |
| ✅ Schedulers | On the server, each instance, each entity. Delay, repeat, tick or time, next tick, end of tick, park, future | 1 | same |
| ➖ Exception handler | Blood's errors are values that the compiler makes you handle, and a trap ends the program | 1 | same |
| ➖ Snapshots | `clone()` of any part is one | 3 | same |
| ✅ Monitoring | Tick time, acquisition time, JFR events | 2 | same |
| ✅ Server flags | About 50 settings: view distance, packet limits, buffers, timeouts | 2 | same |
| ✅ Test kit | `Env` with a fake server, fake connections, event and packet collectors | 1 | same |

## 2. Network

| Feature | What it does | Stage | Bedrock |
|---|---|---|---|
| ✅ Socket server | TCP and Unix sockets, compression, encryption | 1 | differs: NetherNet, WebRTC over UDP |
| ✅ Connection states | Handshake, status, login, configuration, play | 1 | differs |
| ✅ Packets | About 80 from the client and 157 from the server, each a typed record | 1 | differs: its own set |
| ✅ Buffer and templates | Typed binary reader and writer; a packet is declared as a list of fields | 1 | same idea |
| ✅ Packet sending | Grouped, cached, framed, bundled and per-viewer batched sending. An entity comes with all it wears in one frame; a game bundles more by sending `BundleDelimiter` before and after | 2 | differs: a batch a turn, no bundles |
| ✅ Packet listeners | Replace or add a handler for any client packet; events for every packet in and out | 1 | same, through `Tap` |
| ✅ Login modes | Offline, online (Mojang), Velocity, BungeeCord with BungeeGuard; PROXY protocol | 1 | Microsoft's token; no proxies |
| ➖ Player provider | A game keeps what it knows of players in its own state, by id | 1 | same |
| ✅ Server list | MOTD, icon, player sample, legacy pings, open to LAN (`java.Options.announce`) | 1 | differs: one-line MOTD |
| ✅ Configuration phase | Send registries, feature flags and known packs, and put a player back into it later | 1 | none |
| ✅ Cookies and transfers | Store data on the client, send players to another server | 2 | transfer same, cookies always missing |
| ✅ Plugin messages | Custom channels, login plugin requests | 2 | script messages, which only add-ons read |
| ✅ Resource packs | Push, pop, several at once, status callbacks | 2 | differs: only offered at login |
| ➖ Signed chat | Needs Mojang's keys and checks of every message's chain, and chat works without | 3 | none |
| ➖ Debug subscriptions | Can be sent as packets | 3 | none |

## 3. Worlds ("instances")

| Feature | What it does | Stage | Bedrock |
|---|---|---|---|
| ✅ Instance container | A world with its own chunks; as many as you like | 1 | same |
| ✅ Shared instance | Another world on the same chunks, with other players and entities | 2 | same |
| ✅ Chunks and sections | Dynamic chunks, palettes, heightmaps, custom chunk types | 1 | differs on the wire; the Nether shows 128 blocks |
| ✅ Chunk sending | Adapts to each client's speed; view distance per player and instance | 1 | differs: paced by what is still queued |
| ✅ Block get and set | With neighbor updates, block entities, biomes; place and break as a player | 1 | same, ids mapped |
| ✅ Batches | Chunk, absolute and relative block batches, with undo | 2 | same |
| ✅ Generator | Fill, height, relative blocks, biomes; forks that reach into neighbor chunks | 1 | same |
| ✅ Chunk loaders | Interface plus Anvil load and save | 2 | same |
| ✅ Lighting | Block and sky light with relighting | 2 | the client's own job |
| ✅ World border | Size, center, movement, warning | 2 | not drawn, but it holds players in |
| ✅ Time and clocks | World age, time, rate, pause, world clocks, timelines | 1 | same, timelines none |
| ✅ Weather | Rain and thunder, with transitions | 2 | same |
| ✅ Dimensions and biomes | Custom dimension types, biomes, effects, environment attributes | 2 | differs, biomes same |
| ✅ Game rules | Typed rules sent to the client | 3 | same, where it has them |
| ✅ Explosions | A hook and the packet; you decide what breaks | 2 | same, as a particle and a sound |
| ✅ Entity tracker | Finds entities by chunk, range and kind; drives who sees whom | 1 | same |

## 4. Blocks

| Feature | What it does | Stage | Bedrock |
|---|---|---|---|
| ✅ Block | Immutable block state with properties, data, tag values and a handler | 1 | same, ids mapped |
| ➖ Block handler | Events for touching, breaking, placing, using and neighbors changing say which block, and a game matches on it. It ticks the places it keeps itself. Clients get the data of blocks they draw from it, and never that of the rest, such as a chest's | 1 | same |
| ✅ Placement rules | Hook for how a block is placed and reacts to neighbors. **None ship with it** (the demo has two) | 2 | same |
| ✅ Break time | Computed from tool, enchantment-driven attributes and state | 1 | same, but custom tools dig at the item's own speed |
| ✅ Collision shapes | Real shapes for every state, occlusion for light | 1 | same on the server; a client moves by its own shapes |
| ➖ Block predicates and transformers, fluids, sound sets | Predicates are conditions in a `match`, with `Block.is`, `get` and `has_fluid`, and items name the blocks they break and go on. A transformer is `set_block` in `Event.Use`. Java's own entries can be added to with `add_entry`; what a block sounds like isn't in our data | 3 | same, without `add_entry` |
| ✅ Signs, banners, pots, jukeboxes | Typed data, sign editing | 2 | same |

## 5. Entities

| Feature | What it does | Stage | Bedrock |
|---|---|---|---|
| ✅ Entity | Every type; spawn, teleport, remove, velocity, look, pose, fire, glow, name, silence, gravity | 1 | same, no glow |
| ✅ Metadata | 176 typed classes, so a sheep has a color and a display has a scale. All of it as `Detail`, but for what `Entity` and `Player` have fields for | 2 | partly: colors, variants, sizes, ages, moods |
| ✅ Viewers | Automatic by distance, manual, or by a rule for each player | 1 | same |
| ✅ Gear for single viewers | `set_gear_for`, all but saddles | 2 | same |
| ✅ Living entity | Health, damage, death, equipment, arms, elytra, beds, item pickup, knockback | 1 | same |
| ✅ Creatures | Goal groups with target selectors. Goals: melee, ranged, combined, follow, stroll, look around, idle. Here a game's own enum, as in `examples/mobs`, from `nearest`, `sees`, `follow`, `shoot` and `look_at` | 2 | same |
| ✅ Pathfinding | Ground, flying and water, around walls and up steps. No node generators or followers to plug in: a game that wants another way moves the entity itself | 2 | same |
| ✅ Projectiles | Shooting with spread, flight, collision events | 2 | same |
| ✅ Item entities, experience orbs | Merging, pickup, delays | 2 | same |
| ✅ Display entities | Block, item and text displays with interpolation | 2 | stand-ins: a falling block, an item, a name in the air |
| ✅ Interactions, armor stands, item frames, mannequins, vehicles | Full metadata | 2 | vehicles same; frames, mannequins and interactions are invisible |
| ✅ Passengers, leashes | Stacking, leash holders | 2 | same |
| ✅ Attributes | All vanilla ones, with modifiers from code and items | 2 | seven of them |
| ✅ Potion effects | Add, remove, time out, particles | 2 | same, a few don't exist |
| ✅ Damage types | Custom types; entity, projectile and positional damage | 2 | same |
| ✅ Physics | Swept collision against blocks and entities, gravity, drag, custom boxes, line of sight | 1 | same, custom boxes aren't shown |

## 6. Players

| Feature | What it does | Stage | Bedrock |
|---|---|---|---|
| ✅ Movement and input | Position checks by teleport ids, raw key input, flying, sprinting, sneaking | 1 | same, but no `Steer` |
| ✅ Game mode, abilities, permission level | Speeds, instant break, field of view, invulnerable | 1 | same, no field of view |
| ✅ Health, food, experience | Values are shown; you make the rules | 1 | same |
| ✅ Skins and profiles | Set or change a skin. A game asks Mojang through `web`, and `Skin.from_profile` reads the answer; that was only tested with a stand-in for Mojang | 2 | differs: pixels instead of a signed texture |
| ✅ Tab list entry | Display name, listed, order, latency; another one for single viewers with `set_listing_for` | 2 | name and listed or not |
| ✅ Spectate, camera, face a point | `spectate`, `look_at`. Clicks in Java's own menu for spectators only reach `Tap` | 2 | the player is moved along |
| ✅ Respawn, death place, portals | | 2 | same, by way of another dimension |
| ✅ Settings | Language, view distance, hand, skin parts | 1 | language and view distance |
| ✅ Statistics | Shown in the client's screen | 3 | none |

## 7. Items and inventories

| Feature | What it does | Stage | Bedrock |
|---|---|---|---|
| ✅ Item stack | Immutable, builder, amount, custom tags, NBT | 1 | same, ids mapped |
| ✅ Data components | 123 typed components: name, lore, model, food, tool, weapon, equippable, dyes, fireworks, books, maps... | 2 | most; no custom food or tools |
| ✅ Inventories | Every window type, plus typed anvil, beacon, brewing, enchanting, furnace and villager | 1 | furnaces and brewing are real screens, the rest look like a chest |
| ✅ Player inventory | Armor, offhand, crafting slots, cursor | 1 | same, without a crafting result |
| ✅ Clicks | All of them: left, right, shift, drag, double, number keys, drop, bundle; before and after events | 1 | as requests of what moves where, without bundles |
| ✅ Transactions | Add, take or replace with all-or-nothing options | 1 | same |
| ✅ Shared and custom inventories | Several viewers, titles, properties | 1 | same, no font-drawn menus |
| ✅ Enchantments, trims, patterns, instruments, songs | Custom ones through registries | 3 | none |
| ✅ Recipes | Recipe book and displays; you do the crafting | 3 | same; for a slot that takes several items, only the first |

## 8. Events

Here a game gets every event in one `match`, so the first three rows need no code of their own: a condition is a guard, and a feature is a function that the match calls.

| Feature | What it does | Stage | Bedrock |
|---|---|---|---|
| ➖ Event nodes | A game matches on events in one function and calls its features in the order it wants | 1 | same |
| ➖ Local nodes | The event says which world, entity or inventory it is about | 1 | same |
| ➖ Listener options | Ordinary code in the match | 1 | same |
| ✅ Event types | About 100: 57 for players, 18 for entities and projectiles, the rest for items, inventories, instances and the server. Here one enum; what a game does itself, such as spawning something, raises none. Only `Tap` sees who left the loading screen, picked an entity, opened a tab of advancements, stabbed, or asked for another mode with F3 and F4 | 1-3 | same |

## 9. Commands

| Feature | What it does | Stage | Bedrock |
|---|---|---|---|
| ✅ Command tree | Syntaxes, subcommands, aliases, conditions, default executor, sent to the client | 1 | same, as overloads and enums |
| ✅ Arguments | Word, string, literal, group, loop, enum, numbers, ranges, time, UUID, color, NBT, component, item, block, entity selector, positions, particles, registries | 2 | same, but ranges aren't shown and loops are raw text |
| ✅ Suggestions | Callbacks, tooltips, shared suggestion types | 2 | lists sent ahead, which the server can refresh, without tooltips |
| ✅ Senders | Player, console, server | 1 | same |

## 10. What the player reads and sees

| Feature | What it does | Stage | Bedrock |
|---|---|---|---|
| ✅ Text | Adventure components: colors, hover, click, translation, fonts, sprites. A click runs a command instead of a callback on the server | 1 | formatting codes only, and translations |
| ✅ Chat, action bar, titles | Every message is a system message that the game words itself, so chat types aren't used | 1 | same |
| ✅ Boss bars | | 2 | same, without fog, dark sky and music |
| ✅ Sidebar, below name, tab scores | Number formats, line by line updates | 2 | same, but lines are replaced whole |
| ✅ Teams | Prefix, suffix, color, collision, name visibility | 2 | as name tags, without collision |
| ✅ Tab header and footer | | 2 | none |
| ✅ Dialogs | Native screens with bodies, inputs and buttons | 2 | forms; one with inputs has a single submit button, links show their text |
| ✅ Advancements and toasts | Custom tabs, notifications | 3 | toasts only |
| ✅ Books | Open and edit | 3 | a form to read, real editing |
| ✅ Sounds, music, particles, world effects | Custom sound ids, all particle data | 1 | differs: the closest of its own, 32 particles at most |
| ✅ Waypoints, server links, code of conduct, report details, post effects | Packets, with little on top | 3 | waypoints same, the rest none |
| ✅ Audiences | Send to a player, a world, everyone or your own group | 1 | same |

## 11. Data

| Feature | What it does | Stage | Bedrock |
|---|---|---|---|
| ✅ Registries | 37 that can change, with keys, holders and tags; fixed ones for blocks, items, entities, sounds, particles, potions, attributes and more. Typed calls add enchantments, damage types and the like, and `add_entry` adds to any other that is sent to clients. Before anyone joins, and vanilla's entries and tags stay as they are | 1 | custom biomes; not the rest |
| ✅ Generated constants | Names for every vanilla entry, from data files | 1 | needs its own data |
| ➖ Tags | Items, blocks, chunks and worlds carry NBT, which is saved with them, and entities carry words. What needs no saving is ordinary typed state of the game, by id | 1 | same |
| ➖ Codecs | Blood derives JSON; NBT and the network have a schema | 1 | same |
| ✅ NBT, ids, colors, UUIDs | `mc.Nbt` and `parse_snbt`, a type for each registry with `find` and `name`, `parse_color`, `mc.name_uuid` and `std.Uuid` | 1 | same |

## 12. Tools

None of these needs a client, so there is nothing to mark. A dash says that nobody here has needed it.

| Minestom has | Here |
|---|---|
| Points, positions, vectors | `mc.Vec3`, `mc.Pos`, `mc.BlockPos`, `mc.ChunkPos`, `mc.Face` |
| Areas | `bloodyhell.Bounds`, with `Server.blocks_in`; `Server.set_blocks` for changing many at once |
| Block iterators, ray casts | `Server.ray`, `hit_block`, `hit_entity`, `sees` |
| Chunk ranges | `ChunkPos.distance` and two loops |
| Entity finder | `Server.near`, `nearest`, `of_kind`; the selectors in commands |
| Ranges | `bloodyhell.Range` and `IntRange` in commands, `std.Range` in loops |
| Random numbers | `std.rand` |
| Weighted lists | `std.rand` and a running sum |
| Easing | - (displays and the border move smoothly on the client) |
| Cooldowns, durations | `Server.cool_down` for items; `bloodyhell.Timers`, `Server.ticks` and `std.time` for the rest |
| Mojang lookups | `web` for the request, `Skin.from_profile` for the answer |

## What Minestom does not do

All of this is left to you, or to community libraries:

- Combat rules: armor, weapon damage and enchantment effects are only data
- Hunger, healing, drowning, fall damage and fall resets
- Block drops, crafting, smelting, containers that open when clicked
- Redstone, flowing water and lava, crops, block ticks, fire spread
- Most block placement (stairs, doors, fences joining up)
- Mob behavior past the basic goals; mob spawning
- Vanilla terrain and structures
- Bedrock, and any Java version but the current one
- Permissions beyond a level, config files, a plugin loader, a database
- Reading vanilla player files


# Appendix: every type, by package

Implementation classes are left out.

**server** (7): Auth, FeatureFlag, MinecraftServer, ServerFlag, ServerProcess, Tickable, Viewable

**advancements** (7): Advancement, AdvancementAction, AdvancementManager, AdvancementRoot, AdvancementTab, FrameType, Notification

**adventure** (5): AdventurePacketConvertor, ClickCallbackManager, ComponentHolder, MinestomAdventure, MinestomDataComponentValue

**adventure/audience** (6): AudienceProvider, AudienceRegistry, Audiences, IterableAudienceProvider, PacketGroupingAudience, SingleAudienceProvider

**adventure/bossbar** (3): BossBarHolder, BossBarListener, BossBarManager

**adventure/provider** (9): MinestomAnsiComponentSerializerProvider, MinestomClickCallbackProvider, MinestomComponentLoggerProvider, MinestomDataComponentValueConverterProvider, MinestomFlattenerProvider, MinestomGsonComponentSerializerProvider, MinestomLegacyComponentSerializerProvider, MinestomPlainTextComponentSerializerProvider, NBTLegacyHoverEventSerializer

**adventure/serializer/nbt** (2): NbtComponentSerializer, NbtDataComponentValue

**codec** (8): Codec, ComponentCodecs, Decoder, Encoder, Result, StructCodec, Transcoder, TranscoderProxy

**collision** (12): Aerodynamics, BlockBoundingBox, BlockCollision, BoundingBox, CollisionUtils, EntityCollision, EntityCollisionResult, PhysicsResult, PhysicsUtils, RayUtils, Shape, SweepResult

**color** (3): AlphaColor, Color, TeamColor

**command** (8): CommandManager, CommandParser, CommandSender, ConsoleSender, ExecutableCommand, Graph, GraphConverter, ServerSender

**command/builder** (10): ArgumentCallback, Command, CommandContext, CommandData, CommandDispatcher, CommandExecutor, CommandResult, CommandSyntax, ParsedCommand, SimpleCommand

**command/builder/arguments** (12): Argument, ArgumentBoolean, ArgumentCommand, ArgumentEnum, ArgumentGroup, ArgumentLiteral, ArgumentLoop, ArgumentPattern, ArgumentString, ArgumentStringArray, ArgumentType, ArgumentWord

**command/builder/arguments/minecraft** (17): ArgumentBlockState, ArgumentComponent, ArgumentEntity, ArgumentFloatRange, ArgumentHexColor, ArgumentIntRange, ArgumentItemStack, ArgumentKey, ArgumentNbtCompoundTag, ArgumentNbtTag, ArgumentRange, ArgumentResource, ArgumentResourceOrTag, ArgumentTeamColor, ArgumentTime, ArgumentUUID, SuggestionType

**command/builder/arguments/minecraft/registry** (3): ArgumentEntityType, ArgumentParticle, ArgumentRegistry

**command/builder/arguments/number** (5): ArgumentDouble, ArgumentFloat, ArgumentInteger, ArgumentLong, ArgumentNumber

**command/builder/arguments/relative** (4): ArgumentRelativeBlockPosition, ArgumentRelativeVec, ArgumentRelativeVec2, ArgumentRelativeVec3

**command/builder/condition** (2): CommandCondition, Conditions

**command/builder/exception** (2): ArgumentSyntaxException, IllegalCommandStructureException

**command/builder/parser** (6): ArgumentParser, ArgumentQueryResult, CommandParser, CommandQueryResult, CommandSuggestionHolder, ValidSyntaxHolder

**command/builder/suggestion** (3): Suggestion, SuggestionCallback, SuggestionEntry

**component** (3): DataComponent, DataComponentMap, DataComponents

**condition** (1): DataPredicate

**coordinate** (7): Area, BlockVec, ChunkRange, CoordConversion, Point, Pos, Vec

**crypto** (10): ArgumentSignatures, ChatSession, FilterMask, LastSeenMessages, MessageSignature, PlayerPublicKey, SaltSignaturePair, SignatureValidator, SignedMessageBody, SignedMessageHeader

**dialog** (8): Dialog, DialogAction, DialogActionButton, DialogAfterAction, DialogBody, DialogInput, DialogMetadata, RegistryKeyDialog

**entity** (23): Entity, EntityActivity, EntityCreature, EntityPose, EntityProjectile, EntityStatuses, EntityType, EntityView, EquipmentSlot, EquipmentSlotGroup, ExperienceOrb, GameMode, ItemEntity, LivingEntity, MainHand, Metadata, MetadataDef, MetadataHolder, Player, PlayerHand, PlayerSkin, RelativeFlags, VillagerProfession

**entity/ai** (5): EntityAI, EntityAIGroup, EntityAIGroupBuilder, GoalSelector, TargetSelector

**entity/ai/goal** (7): CombinedAttackGoal, DoNothingGoal, FollowTargetGoal, MeleeAttackGoal, RandomLookAroundGoal, RandomStrollGoal, RangedAttackGoal

**entity/ai/target** (2): ClosestEntityTarget, LastEntityDamagerTarget

**entity/attribute** (4): Attribute, AttributeInstance, AttributeModifier, AttributeOperation

**entity/damage** (5): Damage, DamageType, EntityDamage, EntityProjectileDamage, PositionalDamage

**entity/metadata** (7): AbstractVehicleMeta, AgeableMobMeta, EntityMeta, LivingEntityMeta, MobMeta, ObjectDataProvider, PathfinderMobMeta

**entity/metadata/ambient** (2): AmbientCreatureMeta, BatMeta

**entity/metadata/animal** (41): AbstractHorseMeta, AbstractNautilusMeta, AnimalMeta, ArmadilloMeta, BeeMeta, CamelHuskMeta, CamelMeta, ChestedHorseMeta, ChickenMeta, ChickenSoundVariant, ChickenVariant, CowMeta, CowSoundVariant, CowVariant, DonkeyMeta, FoxMeta, FrogMeta, FrogVariant, GoatMeta, HappyGhastMeta, HoglinMeta, HorseMeta, LlamaMeta, MooshroomMeta, MuleMeta, NautilusMeta, OcelotMeta, PandaMeta, PigMeta, PigSoundVariant, PigVariant, PolarBearMeta, RabbitMeta, SheepMeta, SkeletonHorseMeta, SnifferMeta, StriderMeta, TurtleMeta, ZombieHorseMeta, ZombieNautilusMeta, ZombieNautilusVariant

**entity/metadata/animal/tameable** (8): CatMeta, CatSoundVariant, CatVariant, ParrotMeta, TameableAnimalMeta, WolfMeta, WolfSoundVariant, WolfVariant

**entity/metadata/avatar** (3): AvatarMeta, MannequinMeta, PlayerMeta

**entity/metadata/cube** (5): AbstractCubeMeta, MagmaCubeMeta, SlimeMeta, SulfurCubeArchetype, SulfurCubeMeta

**entity/metadata/display** (4): AbstractDisplayMeta, BlockDisplayMeta, ItemDisplayMeta, TextDisplayMeta

**entity/metadata/flying** (3): FlyingMeta, GhastMeta, PhantomMeta

**entity/metadata/golem** (5): AbstractGolemMeta, CopperGolemMeta, IronGolemMeta, ShulkerMeta, SnowGolemMeta

**entity/metadata/item** (12): EyeOfEnderMeta, FireballMeta, IceBallMeta, ItemEntityMeta, LingeringPotionMeta, SmallFireballMeta, SnowballMeta, SplashPotionMeta, ThrownEggMeta, ThrownEnderPearlMeta, ThrownExperienceBottleMeta, ThrownItemProjectileMeta

**entity/metadata/minecart** (9): AbstractMinecartContainerMeta, AbstractMinecartMeta, ChestMinecartMeta, CommandBlockMinecartMeta, FurnaceMinecartMeta, HopperMinecartMeta, MinecartMeta, SpawnerMinecartMeta, TntMinecartMeta

**entity/metadata/monster** (20): BasePiglinMeta, BlazeMeta, BreezeMeta, CaveSpiderMeta, CreakingMeta, CreeperMeta, ElderGuardianMeta, EndermanMeta, EndermiteMeta, GiantMeta, GuardianMeta, MonsterMeta, PiglinBruteMeta, PiglinMeta, SilverfishMeta, SpiderMeta, VexMeta, WardenMeta, WitherMeta, ZoglinMeta

**entity/metadata/monster/raider** (9): AbstractIllagerMeta, EvokerMeta, IllusionerMeta, PillagerMeta, RaiderMeta, RavagerMeta, SpellcasterIllagerMeta, VindicatorMeta, WitchMeta

**entity/metadata/monster/skeleton** (6): AbstractSkeletonMeta, BoggedMeta, ParchedMeta, SkeletonMeta, StrayMeta, WitherSkeletonMeta

**entity/metadata/monster/zombie** (6): DrownedMeta, FrostbiteMeta, HuskMeta, ZombieMeta, ZombieVillagerMeta, ZombifiedPiglinMeta

**entity/metadata/other** (25): AllayMeta, AreaEffectCloudMeta, ArmorStandMeta, BoatMeta, CushionMeta, EndCrystalMeta, EnderDragonMeta, EvokerFangsMeta, ExperienceOrbMeta, FallingBlockMeta, FishingHookMeta, GlowItemFrameMeta, HangingMeta, InteractionMeta, ItemFrameMeta, LeashKnotMeta, LightningBoltMeta, LlamaSpitMeta, MarkerMeta, OminousItemSpawnerMeta, PaintingMeta, PaintingVariant, PrimedTntMeta, ShulkerBulletMeta, TraderLlamaMeta

**entity/metadata/projectile** (11): AbstractArrowMeta, AbstractWindChargeMeta, ArrowMeta, BreezeWindChargeMeta, DragonFireballMeta, FireworkRocketMeta, ProjectileMeta, SpectralArrowMeta, ThrownTridentMeta, WindChargeMeta, WitherSkullMeta

**entity/metadata/villager** (3): AbstractVillagerMeta, VillagerMeta, WanderingTraderMeta

**entity/metadata/water** (6): AgeableWaterAnimalMeta, AxolotlMeta, DolphinMeta, GlowSquidMeta, SquidMeta, WaterAnimalMeta

**entity/metadata/water/fish** (6): AbstractFishMeta, CodMeta, PufferfishMeta, SalmonMeta, TadpoleMeta, TropicalFishMeta

**entity/pathfinding** (5): NavigableEntity, Navigator, PNode, PPath, PathGenerator

**entity/pathfinding/followers** (5): FlyingNodeFollower, GroundNodeFollower, NoPhysicsNodeFollower, NodeFollower, WaterNodeFollower

**entity/pathfinding/generators** (5): FlyingNodeGenerator, GroundNodeGenerator, NodeGenerator, PreciseGroundNodeGenerator, WaterNodeGenerator

**entity/vehicle** (1): PlayerInputs

**event** (9): Event, EventBinding, EventDispatcher, EventFilter, EventHandler, EventListener, EventNode, GlobalEventHandler, ListenerHandle

**event/book** (1): EditBookEvent

**event/entity** (14): EntityAttackEvent, EntityDamageEvent, EntityDeathEvent, EntityDespawnEvent, EntityFireExtinguishEvent, EntityItemMergeEvent, EntityPotionAddEvent, EntityPotionRemoveEvent, EntitySetFireEvent, EntityShootEvent, EntitySpawnEvent, EntityTeleportEvent, EntityTickEvent, EntityVelocityEvent

**event/entity/projectile** (4): ProjectileCollideEvent, ProjectileCollideWithBlockEvent, ProjectileCollideWithEntityEvent, ProjectileUncollideEvent

**event/instance** (9): AddEntityToInstanceEvent, InstanceBlockUpdateEvent, InstanceChunkLoadEvent, InstanceChunkUnloadEvent, InstanceRegisterEvent, InstanceSectionInvalidateEvent, InstanceTickEvent, InstanceUnregisterEvent, RemoveEntityFromInstanceEvent

**event/inventory** (8): CreativeInventoryActionEvent, InventoryBundleItemSelectEvent, InventoryButtonClickEvent, InventoryClickEvent, InventoryCloseEvent, InventoryItemChangeEvent, InventoryOpenEvent, InventoryPreClickEvent

**event/item** (7): EntityEquipEvent, ItemDropEvent, PickupExperienceEvent, PickupItemEvent, PlayerBeginItemUseEvent, PlayerCancelItemUseEvent, PlayerFinishItemUseEvent

**event/player** (57): AdvancementTabEvent, AsyncPlayerConfigurationEvent, AsyncPlayerPreLoginEvent, OutgoingTransferEvent, PlayerAnvilInputEvent, PlayerBlockBreakEvent, PlayerBlockInteractEvent, PlayerBlockPlaceEvent, PlayerCancelDiggingEvent, PlayerChangeDiggingDirectionEvent, PlayerChangeHeldSlotEvent, PlayerChatEvent, PlayerChunkLoadEvent, PlayerChunkUnloadEvent, PlayerCommandEvent, PlayerConfigCustomClickEvent, PlayerCustomClickEvent, PlayerDeathEvent, PlayerDebugSubscriptionsRequestEvent, PlayerDisconnectEvent, PlayerEditSignEvent, PlayerEntityInteractEvent, PlayerFinishDiggingEvent, PlayerGameModeChangeEvent, PlayerGameModeRequestEvent, PlayerGameRulesRequestEvent, PlayerHandAnimationEvent, PlayerInputEvent, PlayerLeaveBedEvent, PlayerLoadedEvent, PlayerMoveEvent, PlayerPacketEvent, PlayerPacketOutEvent, PlayerPickBlockEvent, PlayerPickEntityEvent, PlayerPluginMessageEvent, PlayerResourcePackStatusEvent, PlayerRespawnEvent, PlayerSetGameRulesEvent, PlayerSettingsChangeEvent, PlayerSkinInitEvent, PlayerSpawnEvent, PlayerSpectateEntityEvent, PlayerStabEvent, PlayerStartDiggingEvent, PlayerStartFlyingEvent, PlayerStartFlyingWithElytraEvent, PlayerStartSprintingEvent, PlayerStopFlyingEvent, PlayerStopFlyingWithElytraEvent, PlayerStopSprintingEvent, PlayerSwapItemEvent, PlayerTeleportToEntityEvent, PlayerTickEndEvent, PlayerTickEvent, PlayerUseItemEvent, PlayerUseItemOnBlockEvent

**event/server** (3): ClientPingServerEvent, ServerListPingEvent, ServerTickMonitorEvent

**event/trait** (11): AsyncEvent, BlockEvent, CancellableEvent, EntityEvent, EntityInstanceEvent, InstanceEvent, InventoryEvent, ItemEvent, PlayerEvent, PlayerInstanceEvent, RecursiveEvent

**exception** (2): ExceptionHandler, ExceptionManager

**extras/lan** (2): OpenToLAN, OpenToLANConfig

**game** (1): GameEvent

**gamedata** (1): DataPack

**instance** (15): Chunk, ChunkLoader, Clock, DynamicChunk, EntityTracker, Explosion, ExplosionSupplier, Instance, InstanceContainer, InstanceManager, LightingChunk, Section, SharedInstance, Weather, WorldBorder

**instance/anvil** (2): AnvilLoader, RegionFile

**instance/batch** (5): AbsoluteBlockBatch, Batch, BatchOption, ChunkBatch, RelativeBlockBatch

**instance/block** (7): Block, BlockEntityType, BlockFace, BlockHandler, BlockManager, BlockSoundSet, SignTextSlot

**instance/block/banner** (1): BannerPattern

**instance/block/jukebox** (1): JukeboxSong

**instance/block/pot** (1): DecoratedPotPattern

**instance/block/predicate** (7): BlockPredicate, CollectionPredicate, ComponentPredicateSet, DataComponentPredicate, DataComponentPredicates, NbtPredicate, PropertiesPredicate

**instance/block/rule** (1): BlockPlacementRule

**instance/block/transformer** (1): BlockTransformer

**instance/fluid** (1): Fluid

**instance/gamerule** (1): GameRule

**instance/generator** (3): GenerationUnit, Generator, UnitModifier

**instance/heightmap** (3): Heightmap, MotionBlockingHeightmap, WorldSurfaceHeightmap

**instance/light** (4): BlockLight, Light, LightCompute, SkyLight

**instance/palette** (2): Palette, Palettes

**inventory** (9): AbstractInventory, EquipmentHandler, Inventory, InventoryClickHandler, InventoryProperty, InventoryType, PlayerInventory, TransactionOption, TransactionType

**inventory/click** (5): Click, ClickPreprocessor, ClickType, InventoryClickProcessor, InventoryClickResult

**inventory/type** (6): AnvilInventory, BeaconInventory, BrewingStandInventory, EnchantmentTableInventory, FurnaceInventory, VillagerInventory

**item** (4): ItemAnimation, ItemStack, ItemStackTemplate, Material

**item/armor** (2): TrimMaterial, TrimPattern

**item/book** (1): FilteredText

**item/component** (45): ArmorTrim, AttackRange, AttributeList, BannerPatterns, Bee, BlockPredicates, BlocksAttacks, BrewingFuel, Compostable, Consumable, ConsumeEffect, CookingFuel, CustomData, CustomModelData, DamageResistant, DeathProtection, DebugStickState, EnchantmentList, Equippable, FireworkExplosion, FireworkList, Food, ItemBlockState, ItemRarity, KineticWeapon, LodestoneTracker, MapDecorations, MapPostProcessing, MobVisibility, PiercingWeapon, PotDecorations, PotionContents, SeededContainerLoot, SignText, SuspiciousStewEffects, SwingAnimation, Tool, TooltipDisplay, TypedCustomData, UseCooldown, UseEffects, VillagerFood, Weapon, WritableBookContent, WrittenBookContent

**item/crossbow** (1): CrossbowChargingSounds

**item/dispense** (1): DispenseBehavior

**item/enchant** (10): AttributeEffect, ConditionalEffect, DamageImmunityEffect, EffectComponent, Enchantment, EntityEffect, LevelBasedValue, LocationEffect, TargetedConditionalEffect, ValueEffect

**item/instrument** (1): Instrument

**item/predicate** (1): ItemPredicate

**listener** (30): AbilitiesListener, AdvancementTabListener, AnimationListener, AnvilListener, BlockPlacementListener, BookListener, ChatMessageListener, ChunkBatchListener, CreativeInventoryActionListener, DebugSubscriptionListener, EditSignListener, EntityActionListener, PlayPingListener, PlayStatusListener, PlayerActionListener, PlayerGameModeChangeListener, PlayerHeldListener, PlayerInputListener, PlayerLoadedListener, PlayerPickListener, PlayerPositionListener, PlayerSettingsMenuListener, PlayerSpectatorListener, PlayerTickListener, PlayerVehicleListener, RecipeListener, TabCompleteListener, UseEntityListener, UseItemListener, WindowListener

**listener/common** (6): CookieListener, CustomClickListener, KeepAliveListener, PluginMessageListener, ResourcePackListener, SettingsListener

**listener/manager** (3): PacketListenerManager, PacketPlayListenerConsumer, PacketPrePlayListenerConsumer

**listener/preplay** (4): HandshakeListener, LoginListener, SessionKeyExchange, StatusListener

**loot/number** (2): ResolvableFloat, ResolvableInt

**message** (5): ChatMessageType, ChatPosition, ChatType, ChatTypeDecoration, Messenger

**monitoring** (2): EventsJFR, TickMonitor

**network** (5): ConnectionManager, ConnectionState, NetworkBuffer, NetworkBufferTemplate, PlayerProvider

**network/debug** (2): DebugSubscription, DebugSubscriptions

**network/debug/info** (11): DebugBeeInfo, DebugBrainDump, DebugBreezeInfo, DebugEntityBlockIntersection, DebugGameEventInfo, DebugGameEventListenerInfo, DebugGoalInfo, DebugHiveInfo, DebugPathInfo, DebugPoiInfo, DebugStructureInfo

**network/packet** (6): Packet, PacketParser, PacketReading, PacketRegistry, PacketVanilla, PacketWriting

**network/packet/client** (1): ClientPacket

**network/packet/client/common** (8): ClientCookieResponsePacket, ClientCustomClickActionPacket, ClientKeepAlivePacket, ClientPingRequestPacket, ClientPluginMessagePacket, ClientPongPacket, ClientResourcePackStatusPacket, ClientSettingsPacket

**network/packet/client/configuration** (3): ClientAcceptCodeOfConductPacket, ClientFinishConfigurationPacket, ClientSelectKnownPacksPacket

**network/packet/client/handshake** (1): ClientHandshakePacket

**network/packet/client/login** (5): ClientEncryptionResponsePacket, ClientLoginAcknowledgedPacket, ClientLoginPluginResponsePacket, ClientLoginStartPacket, ClientOptionsAppliedPacket

**network/packet/client/play** (61): ClientAdvancementTabPacket, ClientAttackPacket, ClientChangeDifficultyPacket, ClientChangeGameModePacket, ClientChatAckPacket, ClientChatMessagePacket, ClientChatSessionUpdatePacket, ClientChunkBatchReceivedPacket, ClientClickWindowButtonPacket, ClientClickWindowPacket, ClientCloseWindowPacket, ClientCommandChatPacket, ClientConfigurationAckPacket, ClientCreativeInventoryActionPacket, ClientDebugSubscriptionRequestPacket, ClientEditBookPacket, ClientEntityActionPacket, ClientGenerateStructurePacket, ClientHeldItemChangePacket, ClientInputPacket, ClientInteractEntityPacket, ClientLockDifficultyPacket, ClientNameItemPacket, ClientPickItemFromBlockPacket, ClientPickItemFromEntityPacket, ClientPlaceRecipePacket, ClientPlayerAbilitiesPacket, ClientPlayerActionPacket, ClientPlayerBlockPlacementPacket, ClientPlayerLoadedPacket, ClientPlayerPositionAndRotationPacket, ClientPlayerPositionPacket, ClientPlayerPositionStatusPacket, ClientPlayerRotationPacket, ClientPunchPacket, ClientQueryBlockNbtPacket, ClientQueryEntityNbtPacket, ClientRecipeBookSeenRecipePacket, ClientSelectBundleItemPacket, ClientSelectTradePacket, ClientSetBeaconEffectPacket, ClientSetGameRulesPacket, ClientSetRecipeBookStatePacket, ClientSetTestBlockPacket, ClientSignedCommandChatPacket, ClientSpectatorActionPacket, ClientStatusPacket, ClientSteerBoatPacket, ClientTabCompletePacket, ClientTeleportConfirmPacket, ClientTeleportToEntityPacket, ClientTestInstanceBlockActionPacket, ClientTickEndPacket, ClientUpdateCommandBlockMinecartPacket, ClientUpdateCommandBlockPacket, ClientUpdateJigsawBlockPacket, ClientUpdateSignPacket, ClientUpdateStructureBlockPacket, ClientUseItemPacket, ClientVehicleMovePacket, ClientWindowSlotStatePacket

**network/packet/client/status** (2): LegacyServerListPingPacket, StatusRequestPacket

**network/packet/server** (5): BufferedPacket, CachedPacket, FramedPacket, SendablePacket, ServerPacket

**network/packet/server/common** (16): ClearDialogPacket, CookieRequestPacket, CookieStorePacket, CustomReportDetailsPacket, DisconnectPacket, KeepAlivePacket, PingPacket, PingResponsePacket, PluginMessagePacket, PostEffectsPacket, ResourcePackPopPacket, ResourcePackPushPacket, ServerLinksPacket, ShowDialogPacket, TagsPacket, TransferPacket

**network/packet/server/configuration** (6): CodeOfConductPacket, FinishConfigurationPacket, RegistryDataPacket, ResetChatPacket, SelectKnownPacksPacket, UpdateEnabledFeaturesPacket

**network/packet/server/login** (6): ApplyOptionsPacket, EncryptionRequestPacket, LoginDisconnectPacket, LoginPluginRequestPacket, LoginSuccessPacket, SetCompressionPacket

**network/packet/server/play** (130): AcknowledgeBlockChangePacket, ActionBarPacket, AdvancementsPacket, AttachEntityPacket, BlockActionPacket, BlockBreakAnimationPacket, BlockChangePacket, BlockEntityDataPacket, BossBarPacket, BundlePacket, CameraPacket, ChangeGameStatePacket, ChunkBatchFinishedPacket, ChunkBatchStartPacket, ChunkBiomesPacket, ChunkDataPacket, ClearTitlesPacket, CloseWindowPacket, CollectItemPacket, CustomChatCompletionPacket, DamageEventPacket, DeathCombatEventPacket, DebugBlockValuePacket, DebugChunkValuePacket, DebugEntityValuePacket, DebugEventPacket, DebugSamplePacket, DeclareCommandsPacket, DeclareRecipesPacket, DeleteChatPacket, DestroyEntitiesPacket, DisguisedChatPacket, DisplayScoreboardPacket, EndCombatEventPacket, EnterCombatEventPacket, EntityAnimationPacket, EntityAttributesPacket, EntityEffectPacket, EntityEquipmentPacket, EntityHeadLookPacket, EntityImpulsePacket, EntityMetaDataPacket, EntityPositionAndRotationPacket, EntityPositionPacket, EntityPositionSyncPacket, EntityRotationPacket, EntitySoundEffectPacket, EntityStatusPacket, EntityTeleportPacket, EntityVelocityPacket, ExplosionPacket, FacePlayerPacket, GameRuleValuesPacket, GameTestHighlightPosPacket, HeldItemChangePacket, HitAnimationPacket, InitializeWorldBorderPacket, JoinGamePacket, LowDiskSpaceWarningPacket, MapDataPacket, MoveMinecartPacket, MovementProperties, MultiBlockChangePacket, NbtQueryResponsePacket, OpenBookPacket, OpenHorseWindowPacket, OpenSignEditorPacket, OpenWindowPacket, ParticlePacket, PlaceGhostRecipePacket, PlayerAbilitiesPacket, PlayerChatMessagePacket, PlayerInfoRemovePacket, PlayerInfoUpdatePacket, PlayerListHeaderAndFooterPacket, PlayerPositionAndLookPacket, PlayerRotationPacket, ProjectilePowerPacket, RecipeBookAddPacket, RecipeBookRemovePacket, RecipeBookSettingsPacket, RemoveEntityEffectPacket, ResetScorePacket, RespawnPacket, ScoreboardObjectivePacket, SelectAdvancementTabPacket, ServerDataPacket, ServerDifficultyPacket, SetCooldownPacket, SetCursorItemPacket, SetExperiencePacket, SetPassengersPacket, SetPlayerInventorySlotPacket, SetSlotPacket, SetTickStatePacket, SetTimePacket, SetTitleSubTitlePacket, SetTitleTextPacket, SetTitleTimePacket, SetTransientBlockPacket, SoundEffectPacket, SpawnEntityPacket, SpawnPositionPacket, StartConfigurationPacket, StatisticsPacket, StopSoundPacket, SwingAnimationPacket, SystemChatPacket, TabCompletePacket, TeamsPacket, TestInstanceBlockStatus, TickStepPacket, TrackedWaypointPacket, TradeListPacket, UnloadChunkPacket, UpdateHealthPacket, UpdateLightPacket, UpdateScorePacket, UpdateSimulationDistancePacket, UpdateViewDistancePacket, UpdateViewPositionPacket, VehicleMovePacket, WindowItemsPacket, WindowPropertyPacket, WorldBorderCenterPacket, WorldBorderLerpSizePacket, WorldBorderSizePacket, WorldBorderWarningDelayPacket, WorldBorderWarningReachPacket, WorldEventPacket

**network/packet/server/play/data** (6): ChunkData, LightData, PlayerSpawnInfo, PositionPath, VecDelta, WorldPos

**network/packet/server/status** (1): ResponsePacket

**network/player** (6): ClientSettings, GameProfile, PlayerConnection, PlayerSocketConnection, ProxyProtocolDecoder, ResolvableProfile

**network/plugin** (2): LoginPlugin, LoginPluginMessageProcessor

**network/socket** (2): ConnectionFactory, Server

**particle** (1): Particle

**ping** (2): ServerListPingType, Status

**potion** (5): CustomPotionEffect, Potion, PotionEffect, PotionType, TimedPotion

**property** (2): ServerProperties, ServerProperty

**recipe** (4): Ingredient, Recipe, RecipeManager, RecipeProperty

**recipe/display** (2): RecipeDisplay, SlotDisplay

**registry** (15): DynamicRegistry, Holder, HolderSet, Registries, Registry, RegistryCodecs, RegistryData, RegistryKey, RegistryNetworkTypes, RegistryTag, RegistryTranscoder, StaticProtocolObject, StaticRegistry, TagKey, VanillaRegistries

**scoreboard** (7): BelowNameTag, Scoreboard, Sidebar, TabList, Team, TeamBuilder, TeamManager

**snapshot** (8): ChunkSnapshot, EntitySnapshot, InstanceSnapshot, PlayerSnapshot, ServerSnapshot, Snapshot, SnapshotUpdater, Snapshotable

**sound** (5): BlockSoundType, BuiltinSoundEvent, CustomSoundEvent, Music, SoundEvent

**statistic** (3): PlayerStatistic, StatisticCategory, StatisticType

**tag** (10): Serializers, StaticIntMap, Tag, TagHandler, TagNbtSeparator, TagReadable, TagRecord, TagSerializer, TagWritable, Taggable

**thread** (10): Acquirable, AcquirableCollection, AcquirableOwnershipException, AcquirableSource, Acquired, MinestomThread, ThreadDispatcher, ThreadProvider, TickSchedulerThread, TickThread

**timer** (6): ExecutionType, Schedulable, Scheduler, SchedulerManager, Task, TaskSchedule

**utils** (20): ArrayUtils, Direction, Ease, EaseFunction, Either, FloatProvider, IntProvider, MajorMinorVersion, MathUtils, ObjectPool, PacketSendingUtils, PacketViewableUtils, Range, Rotation, StringUtils, ThrowingFunction, TickUtils, UUIDUtils, Unit, WeightedList

**utils/async** (1): AsyncUtils

**utils/block** (3): BlockBreakCalculation, BlockIterator, BlockUtils

**utils/callback** (2): CommandCallback, OptionalCallback

**utils/chunk** (5): ChunkCache, ChunkCallback, ChunkSupplier, ChunkUpdateLimitChecker, ChunkUtils

**utils/collection** (6): AutoIncrementMap, ConcurrentMessageQueues, IntMappedArray, MappedCollection, MergedMap, ObjectArray

**utils/crypto** (1): KeyUtils

**utils/entity** (2): EntityFinder, EntityUtils

**utils/identity** (1): NamedAndIdentified

**utils/inventory** (1): PlayerInventoryUtils

**utils/json** (1): JsonUtil

**utils/location** (1): RelativeVec

**utils/mojang** (1): MojangUtils

**utils/nbt** (3): BinaryTagReader, BinaryTagUtil, BinaryTagWriter

**utils/position** (1): PositionUtils

**utils/time** (3): Cooldown, Tick, TimeUnit

**utils/url** (1): URLUtils

**utils/validate** (1): Check

**world** (3): Difficulty, DimensionType, MoonPhase

**world/attribute** (16): AlphaFloat, AmbientParticle, AmbientSounds, BackgroundMusic, BedRule, BlendToGray, BooleanModifier, ColorModifier, EnvironmentAttribute, EnvironmentAttributeMap, EnvironmentAttributeTypes, EnvironmentAttributes, FloatModifier, ListModifier, MobSpawnSettings, MobSpawnSettingsModifier

**world/biome** (2): Biome, BiomeEffects

**world/clock** (2): ClockTimeMarker, WorldClock

**world/generation** (4): BlockStateProvider, NormalNoise, PositionPredicate, VerticalAnchor

**world/timeline** (1): Timeline

**generated constants** (88): ArgumentParserType, AttributeKeys, Attributes, BannerPatternTags, BannerPatterns, BiomeTags, Biomes, BlockEntityTypeKeys, BlockEntityTypes, BlockKeys, BlockSoundSets, BlockStateProviders, BlockTags, BlockTransformers, Blocks, BuiltinRegistries, CatSoundVariants, CatVariants, ChatTypes, ChickenSoundVariants, ChickenVariants, ClockTimeMarkers, ConsumeEffectType, CowSoundVariants, CowVariants, DamageTypeTags, DamageTypes, DecoratedPotPatterns, DialogTags, Dialogs, DimensionTypes, DispenseBehaviors, DyeColor, EnchantmentTags, Enchantments, EntityTypeKeys, EntityTypeTags, EntityTypes, FeatureFlagKeys, FeatureFlags, FluidKeys, FluidTags, Fluids, FrogVariants, GameEventKeys, GameEventTags, GameEvents, GameRuleKeys, GameRules, InstrumentTags, Instruments, JukeboxSongs, MaterialKeys, MaterialTags, Materials, MinecraftConstants, PaintingVariantTags, PaintingVariants, ParticleKeys, Particles, PigSoundVariants, PigVariants, PotionEffectKeys, PotionEffects, PotionTypeKeys, PotionTypeTags, PotionTypes, RecipeBookCategory, RecipeDisplayType, RecipeType, SlotDisplayType, SoundEventKeys, SoundEvents, StatisticTypeKeys, StatisticTypes, SulfurCubeArchetypes, TimelineTags, Timelines, TrimMaterials, TrimPatterns, VillagerProfessionKeys, VillagerProfessions, VillagerType, WolfSoundVariants, WolfVariants, WorldClocks, WorldEvent, ZombieNautilusVariants
