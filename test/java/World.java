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
import net.minecraft.world.ticks.ProtoChunkTicks;
import net.minecraft.world.level.storage.TagValueInput;

/** The chunks received so far. Problems that the real client passes over in silence become warnings. */
final class World {
    private record Column(LevelChunkSection[] sections, Map<BlockPos, CompoundTag> blockEntities, DataLayer[] sky, DataLayer[] block) { }

    final int minY, height;
    private final RegistryAccess registries;
    private final PalettedContainerFactory containers;
    private final Map<ChunkPos, Column> columns = new HashMap<>();
    private int centerX, centerZ, radius;

    World(RegistryAccess registries, int minY, int height, int viewDistance) {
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
        var column = new Column(new LevelChunkSection[height >> 4], new HashMap<>(), new DataLayer[(height >> 4) + 2], new DataLayer[(height >> 4) + 2]);
        FriendlyByteBuf buffer = data.getReadBuffer();
        for (int i = 0; i < column.sections.length; i++) {
            var section = column.sections[i] = new LevelChunkSection(containers);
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
        columns.put(new ChunkPos(x, z), column);
        data.forEachBlockEntityTag(x, z, (pos, type, tag) -> setBlockEntity(pos.immutable(), type, tag));
        light(x, z, light);
    }

    void unload(ChunkPos pos) {
        columns.remove(pos);
    }

    void light(int x, int z, ClientboundLightUpdatePacketData light) {
        Column column = column(x, z);
        if (column == null) {
            warn("light for chunk " + x + "," + z + ", which is not loaded");
            return;
        }
        light(column.sky, light.skyYMask(), light.emptySkyYMask(), light.skyUpdates());
        light(column.block, light.blockYMask(), light.emptyBlockYMask(), light.blockUpdates());
    }

    private static void light(DataLayer[] layers, BitSet filled, BitSet empty, List<byte[]> updates) {
        if (filled.cardinality() != updates.size() || Math.max(filled.length(), empty.length()) > layers.length)
            throw new IllegalStateException("Light masks " + filled + " and " + empty + " do not fit " + updates.size() + " arrays and " + layers.length + " sections");
        Iterator<byte[]> next = updates.iterator();
        for (int i = 0; i < layers.length; i++)
            if (filled.get(i)) layers[i] = new DataLayer(next.next().clone());
            else if (empty.get(i)) layers[i] = new DataLayer();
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
        column.sections[pos.getY() - minY >> 4].setBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15, state);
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
        var biome = column.sections[pos.getY() - minY >> 4].getBiome(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
        Peer.emit("block", "x", pos.getX(), "y", pos.getY(), "z", pos.getZ(), "loaded", true,
                "state", BlockStateParser.serialize(state), "stateId", Block.getId(state), "biome", biome.getRegisteredName(),
                "skyLight", light(column.sky, pos), "blockLight", light(column.block, pos), "blockEntity", tag == null ? null : tag.toString());
    }

    /** Null when the server never sent light for that section. */
    private Integer light(DataLayer[] layers, BlockPos pos) {
        DataLayer layer = layers[(pos.getY() - minY >> 4) + 1];
        return layer == null ? null : layer.get(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
    }

    /** Lights the received blocks with vanilla's engine and compares, in chunks whose neighbors are all here. */
    void compareLight(boolean sky) {
        var bounds = LevelHeightAccessor.create(minY, height);
        Map<ChunkPos, ProtoChunk> chunks = new HashMap<>();
        columns.forEach((pos, column) -> {
            var chunk = new ProtoChunk(pos, UpgradeData.EMPTY, column.sections, new ProtoChunkTicks<>(), new ProtoChunkTicks<>(), bounds, containers, null);
            chunk.initializeLightSources();
            chunks.put(pos, chunk);
        });
        var engine = new LevelLightEngine(new LightChunkGetter() {
            @Override public LightChunk getChunkForLighting(int x, int z) { return chunks.get(new ChunkPos(x, z)); }
            @Override public BlockGetter getLevel() { return EmptyBlockGetter.INSTANCE; }
        }, true, sky);
        chunks.forEach((pos, chunk) -> {
            for (int i = 0; i < chunk.getSections().length; i++)
                if (!chunk.getSections()[i].hasOnlyAir()) engine.updateSectionStatus(SectionPos.of(pos, (minY >> 4) + i), false);
        });
        chunks.keySet().forEach(engine::propagateLightSources);
        engine.runLightUpdates();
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
                var listener = engine.getLayerListener(layer);
                DataLayer[] ours = layer == LightLayer.SKY ? entry.getValue().sky : entry.getValue().block;
                for (int i = 0; i < height; i++)
                    for (int k = 0; k < 256; k++) {
                        at.set(pos.getMinBlockX() + (k & 15), minY + i, pos.getMinBlockZ() + (k >> 4));
                        int want = listener.getLightValue(at), got = ours[(i >> 4) + 1] == null ? -1 : ours[(i >> 4) + 1].get(k & 15, i & 15, k >> 4);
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
