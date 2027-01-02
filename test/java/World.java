import java.util.*;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.*;
import net.minecraft.util.*;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.*;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.ticks.ProtoChunkTicks;
import net.minecraft.world.level.storage.TagValueInput;

/** The chunks received so far, lit by vanilla's engine the way the real client does it: the server's light is put in, and changed blocks are worked out. Problems that the real client passes over in silence become warnings. */
final class World {
    private record Column(LevelChunkSection[] sections, Map<BlockPos, CompoundTag> blockEntities, ProtoChunk chunk) { }

    final int minY, height;
    private final RegistryAccess registries;
    private final PalettedContainerFactory containers;
    private final Map<ChunkPos, Column> columns = new HashMap<>();
    private final boolean sky;
    private final LevelLightEngine engine;
    private int centerX, centerZ, radius;

    World(RegistryAccess registries, int minY, int height, int viewDistance, boolean sky) {
        this.sky = sky;
        engine = new LevelLightEngine(new LightChunkGetter() {
            @Override public LightChunk getChunkForLighting(int x, int z) {
                Column column = columns.get(new ChunkPos(x, z));
                return column == null ? null : column.chunk;
            }
            @Override public BlockGetter getLevel() { return EmptyBlockGetter.INSTANCE; }
        }, true, sky);
        this.registries = registries;
        this.minY = minY;
        this.height = height;
        containers = PalettedContainerFactory.create(registries);
        setViewDistance(viewDistance);
    }

    void setViewDistance(int chunks) {
        radius = Math.max(2, chunks) + 3;
    }

    void setCenter(int x, int z) {
        centerX = x;
        centerZ = z;
    }

    private Column column(int x, int z) {
        boolean inRange = Math.abs(x - centerX) <= radius && Math.abs(z - centerZ) <= radius;
        return inRange ? columns.get(new ChunkPos(x, z)) : null;
    }

    /** The real client draws the player's section, and so leaves the loading screen, only with all eight neighbors present. */
    boolean readyAround(BlockPos pos) {
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++)
                if (column((pos.getX() >> 4) + dx, (pos.getZ() >> 4) + dz) == null) return false;
        return true;
    }

    boolean outsideHeight(int y) {
        return y < minY || y >= minY + height;
    }

    void load(int x, int z, ClientboundLevelChunkPacketData data, ClientboundLightUpdatePacketData light) {
        if (Math.abs(x - centerX) > radius || Math.abs(z - centerZ) > radius) {
            warn("client ignored chunk " + x + "," + z + ": out of view range " + radius + " around chunk " + centerX + "," + centerZ);
            return;
        }
        var at = new ChunkPos(x, z);
        var read = new LevelChunkSection[height >> 4];
        FriendlyByteBuf buffer = data.getReadBuffer();
        for (int i = 0; i < read.length; i++) {
            var section = read[i] = new LevelChunkSection(containers);
            int from = buffer.readerIndex();
            try {
                section.read(buffer);
            } catch (RuntimeException e) {
                byte[] start = new byte[Math.min(24, buffer.writerIndex() - from)];
                buffer.getBytes(from, start);
                throw new IllegalStateException("chunk " + x + "," + z + " section " + i + " from byte " + from + ": " + HexFormat.of().formatHex(start), e);
            }
            boolean onlyAir = section.hasOnlyAir(), fluid = section.hasFluid();
            section.recalcBlockCounts();
            if (onlyAir != section.hasOnlyAir() || fluid != section.hasFluid())
                warn("chunk " + x + "," + z + " section " + i + " has wrong block or fluid counts, so the client would not draw it correctly");
        }
        if (buffer.isReadable()) warn("chunk " + x + "," + z + " has " + buffer.readableBytes() + " bytes after its last section");
        int bits = Mth.ceillog2(height + 1), longs = Mth.positiveCeilDiv(256, 64 / bits);
        data.getHeightmaps().forEach((type, raw) -> {
            if (raw.length != longs) warn("client ignored heightmap " + type + " of chunk " + x + "," + z + ": " + raw.length + " longs, expected " + longs);
        });
        var column = new Column(read, new HashMap<>(), proto(at, read));
        columns.put(at, column);
        data.forEachBlockEntityTag(x, z, (pos, type, tag) -> setBlockEntity(pos.immutable(), type, tag));
        light(x, z, light);
        // Those above and below the world may be left out.
        int all = read.length;
        if (light.blockYMask().cardinality() + light.emptyBlockYMask().cardinality() < all || sky && light.skyYMask().cardinality() + light.emptySkyYMask().cardinality() < all)
            warn("chunk " + x + "," + z + " came without some of its light");
        for (int i = 0; i < read.length; i++) engine.updateSectionStatus(SectionPos.of(at, (minY >> 4) + i), read[i].hasOnlyAir());
    }

    private ProtoChunk proto(ChunkPos pos, LevelChunkSection[] sections) {
        var chunk = new ProtoChunk(pos, UpgradeData.EMPTY, sections, new ProtoChunkTicks<>(), new ProtoChunkTicks<>(), LevelHeightAccessor.create(minY, height), containers, null);
        chunk.initializeLightSources();
        return chunk;
    }

    void unload(ChunkPos pos) {
        columns.remove(pos);
        engine.setLightEnabled(pos, false);
        for (int i = -1; i <= height >> 4; i++) {
            var section = SectionPos.of(pos, (minY >> 4) + i);
            engine.queueSectionData(LightLayer.BLOCK, section, null);
            engine.queueSectionData(LightLayer.SKY, section, null);
            if (i >= 0 && i < height >> 4) engine.updateSectionStatus(section, true);
        }
    }

    void light(int x, int z, ClientboundLightUpdatePacketData light) {
        Column column = column(x, z);
        if (column == null) {
            warn("light for chunk " + x + "," + z + ", which is not loaded");
            return;
        }
        var pos = new ChunkPos(x, z);
        light(pos, LightLayer.SKY, light.skyYMask(), light.emptySkyYMask(), light.skyUpdates());
        light(pos, LightLayer.BLOCK, light.blockYMask(), light.emptyBlockYMask(), light.blockUpdates());
        engine.setLightEnabled(pos, true);
    }

    private void light(ChunkPos pos, LightLayer layer, BitSet filled, BitSet empty, List<byte[]> updates) {
        if (filled.cardinality() != updates.size() || Math.max(filled.length(), empty.length()) > (height >> 4) + 2)
            throw new IllegalStateException("Light masks " + filled + " and " + empty + " do not fit " + updates.size() + " arrays and " + ((height >> 4) + 2) + " sections");
        Iterator<byte[]> next = updates.iterator();
        for (int i = 0; i < (height >> 4) + 2; i++)
            if (filled.get(i) || empty.get(i))
                engine.queueSectionData(layer, SectionPos.of(pos, (minY >> 4) + i - 1), filled.get(i) ? new DataLayer(next.next().clone()) : new DataLayer());
    }

    void setBiomes(ChunkPos pos, FriendlyByteBuf buffer) {
        Column column = column(pos.x(), pos.z());
        if (column == null) warn("client ignored biomes for chunk " + pos + ", which is not loaded");
        else for (LevelChunkSection section : column.sections) section.readBiomes(buffer);
    }

    BlockState state(BlockPos pos) {
        Column column = column(pos.getX() >> 4, pos.getZ() >> 4);
        if (column == null || outsideHeight(pos.getY())) return null;
        return column.sections[pos.getY() - minY >> 4].getBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
    }

    void setBlock(BlockPos pos, BlockState state) {
        BlockState old = state(pos);
        if (old == null) {
            warn("client ignored block change at " + pos.toShortString() + ", which is not loaded");
            return;
        }
        Column column = column(pos.getX() >> 4, pos.getZ() >> 4);
        LevelChunkSection section = column.sections[pos.getY() - minY >> 4];
        boolean wasAir = section.hasOnlyAir();
        section.setBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15, state);
        if (wasAir != section.hasOnlyAir()) engine.updateSectionStatus(pos, section.hasOnlyAir());
        if (LightEngine.hasDifferentLightProperties(old, state)) {
            column.chunk.getSkyLightSources().update(column.chunk, pos.getX() & 15, pos.getY(), pos.getZ() & 15);
            engine.checkBlock(pos);
        }
        if (!old.is(state.getBlock())) column.blockEntities.remove(pos);
        Peer.emit("block_change", "x", pos.getX(), "y", pos.getY(), "z", pos.getZ(), "state", BlockStateParser.serialize(state));
    }

    void setBlockEntity(BlockPos pos, BlockEntityType<?> type, CompoundTag tag) {
        BlockState state = state(pos);
        if (state == null || !type.isValid(state)) {
            warn("client ignored block entity " + type.builtInRegistryHolder().key().identifier() + " at " + pos.toShortString() + " on " + state);
            return;
        }
        if (tag != null) {
            var problems = new ProblemReporter.Collector();
            type.create(pos, state).loadWithComponents(TagValueInput.create(problems, registries, tag));
            if (problems.hasAnyProblems()) warn("block entity at " + pos.toShortString() + ": " + problems.getReport());
        }
        column(pos.getX() >> 4, pos.getZ() >> 4).blockEntities.put(pos, tag == null ? new CompoundTag() : tag);
    }

    void report(BlockPos pos) {
        BlockState state = state(pos);
        if (state == null) {
            Peer.emit("block", "x", pos.getX(), "y", pos.getY(), "z", pos.getZ(), "loaded", false);
            return;
        }
        Column column = column(pos.getX() >> 4, pos.getZ() >> 4);
        CompoundTag tag = column.blockEntities.get(pos);
        engine.runLightUpdates();
        var biome = column.sections[pos.getY() - minY >> 4].getBiome(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
        Peer.emit("block", "x", pos.getX(), "y", pos.getY(), "z", pos.getZ(), "loaded", true,
                "state", BlockStateParser.serialize(state), "stateId", Block.getId(state), "biome", biome.getRegisteredName(),
                "skyLight", engine.getLayerListener(LightLayer.SKY).getLightValue(pos), "blockLight", engine.getLayerListener(LightLayer.BLOCK).getLightValue(pos), "blockEntity", tag == null ? null : tag.toString());
    }

    /** Lights the received blocks from scratch and compares, in chunks whose neighbors are all here. */
    void compareLight() {
        engine.runLightUpdates();
        Map<ChunkPos, ProtoChunk> chunks = new HashMap<>();
        columns.forEach((pos, column) -> chunks.put(pos, proto(pos, column.sections)));
        var fresh = new LevelLightEngine(new LightChunkGetter() {
            @Override public LightChunk getChunkForLighting(int x, int z) { return chunks.get(new ChunkPos(x, z)); }
            @Override public BlockGetter getLevel() { return EmptyBlockGetter.INSTANCE; }
        }, true, sky);
        chunks.forEach((pos, chunk) -> {
            for (int i = 0; i < chunk.getSections().length; i++)
                if (!chunk.getSections()[i].hasOnlyAir()) fresh.updateSectionStatus(SectionPos.of(pos, (minY >> 4) + i), false);
        });
        chunks.keySet().forEach(fresh::propagateLightSources);
        fresh.runLightUpdates();
        int compared = 0, wrong = 0, lit = 0;
        String first = null;
        var at = new BlockPos.MutableBlockPos();
        for (var entry : columns.entrySet()) {
            ChunkPos pos = entry.getKey();
            boolean inside = true;
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) inside &= columns.containsKey(new ChunkPos(pos.x() + dx, pos.z() + dz));
            if (!inside) continue;
            compared++;
            for (LightLayer layer : sky ? LightLayer.values() : new LightLayer[] {LightLayer.BLOCK}) {
                var listener = fresh.getLayerListener(layer);
                var ours = engine.getLayerListener(layer);
                for (int i = 0; i < height; i++)
                    for (int k = 0; k < 256; k++) {
                        at.set(pos.getMinBlockX() + (k & 15), minY + i, pos.getMinBlockZ() + (k >> 4));
                        int want = listener.getLightValue(at), got = ours.getLightValue(at);
                        if (want != 0 && want != 15) lit++;
                        if (want == got) continue;
                        wrong++;
                        if (first == null) first = layer + " at " + at.toShortString() + ": " + got + " instead of " + want;
                    }
            }
        }
        Peer.emit("light", "chunks", compared, "partlyLit", lit, "wrong", wrong, "first", first);
    }

    static void warn(String message) {
        Peer.emit("warning", "message", message);
    }
}
