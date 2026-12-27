import com.google.common.hash.*;
import com.mojang.datafixers.DataFixer;
import java.nio.file.*;
import java.util.*;
import net.minecraft.SharedConstants;
import net.minecraft.core.*;
import net.minecraft.nbt.*;
import net.minecraft.util.datafix.*;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.*;
import net.minecraft.world.level.chunk.storage.*;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LevelLightEngine;

/**
 * Reads region files with vanilla's own code: `REGION_FOLDER LOWEST_SECTION SECTIONS SKY`. One line for each finished
 * chunk, with hashes of every block, biome and light, the heights, and all else as text. Whatever vanilla logs goes to
 * stderr. With `entities` as the only other argument it prints what lives there.
 */
final class Anvil {
    /** `args` start with the word that chose this. */
    static int run(String[] args) throws Exception {
        var out = new StringBuilder();
        var info = new RegionStorageInfo("test", Level.OVERWORLD, "chunk");
        Path folder = Path.of(args[1]);
        var registries = Registries.vanilla();
        List<Path> files;
        try (var list = Files.list(folder)) { files = list.filter(p -> p.toString().endsWith(".mca")).sorted().toList(); }
        Map<ChunkPos, CompoundTag> chunks = new LinkedHashMap<>();
        for (Path file : files) {
            String[] part = file.getFileName().toString().split("\\.");
            try (var region = new RegionFile(info, file, folder, false)) {
                for (int i = 0; i < 1024; i++) {
                    var pos = new ChunkPos(Integer.parseInt(part[1]) * 32 + (i & 31), Integer.parseInt(part[2]) * 32 + (i >> 5));
                    if (region.hasChunk(pos)) try (var in = region.getChunkDataInputStream(pos)) { chunks.put(pos, NbtIo.read(in)); }
                }
            }
        }
        if (args[2].equals("entities")) chunks.forEach((pos, tag) -> out.append(pos.x()).append(' ').append(pos.z()).append(' ').append(tag).append('\n'));
        else chunks(out, registries, chunks, Integer.parseInt(args[2]), Integer.parseInt(args[3]), args[4].equals("true"));
        System.out.print(out);
        System.out.flush();
        return 0;
    }

    private static void chunks(StringBuilder out, RegistryAccess registries, Map<ChunkPos, CompoundTag> tags, int low, int count, boolean hasSky) {
        var height = LevelHeightAccessor.create(low * 16, count * 16);
        var containers = PalettedContainerFactory.create(registries);
        // Which light vanilla keeps depends on the blocks of the chunks around, so all go into one engine.
        Map<ChunkPos, LightChunk> loaded = new HashMap<>();
        var engine = new LevelLightEngine(new LightChunkGetter() {
            @Override public LightChunk getChunkForLighting(int x, int z) { return loaded.get(new ChunkPos(x, z)); }
            @Override public BlockGetter getLevel() { return EmptyBlockGetter.INSTANCE; }
        }, true, hasSky);
        Map<ChunkPos, SerializableChunkData> all = new LinkedHashMap<>();
        tags.replaceAll((pos, tag) -> {
            int version = NbtUtils.getDataVersion(tag, 0);
            boolean old = version < SharedConstants.getCurrentVersion().dataVersion().version();
            return old ? DataFixTypes.CHUNK.updateToCurrentVersion(DataFixers.getDataFixer(), tag, version) : tag;
        });
        tags.forEach((pos, tag) -> {
            var data = SerializableChunkData.parse(height, containers, tag);
            if (data == null) return;
            all.put(pos, data);
            var chunk = new ProtoChunk(pos, UpgradeData.EMPTY, height, containers, null);
            for (var section : data.sectionData()) {
                int i = section.y() - low;
                if (section.chunkSection() != null && i >= 0 && i < count) chunk.getSections()[i] = section.chunkSection();
            }
            chunk.initializeLightSources();
            loaded.put(pos, chunk);
            // In the order of a server that loads the chunk.
            for (var section : data.sectionData()) {
                var at = SectionPos.of(pos, section.y());
                if (section.blockLight() != null) engine.queueSectionData(LightLayer.BLOCK, at, section.blockLight());
                if (section.skyLight() != null && hasSky) engine.queueSectionData(LightLayer.SKY, at, section.skyLight());
            }
            for (var section : data.sectionData())
                if (section.chunkSection() != null && !section.chunkSection().hasOnlyAir()) engine.updateSectionStatus(SectionPos.of(pos, section.y()), false);
            engine.setLightEnabled(pos, true);
        });
        engine.runLightUpdates();
        all.forEach((pos, data) -> {
            // Of a chunk that was finished in an older version vanilla makes some steps again.
            String status = tags.get(pos).getCompoundOrEmpty("retrogen").getStringOr("target_status", data.chunkStatus().toString());
            if (status.endsWith("full")) chunk(out, registries, engine, pos, data, tags.get(pos), low, count, hasSky);
        });
    }

    private static void chunk(StringBuilder out, RegistryAccess registries, LevelLightEngine engine, ChunkPos pos, SerializableChunkData data, CompoundTag tag,
            int low, int count, boolean hasSky) {
        var ids = registries.lookupOrThrow(net.minecraft.core.registries.Registries.BIOME);
        Hasher blocks = hash(), biomes = hash(), sky = hash(), glow = hash();
        var sections = new TreeMap<Integer, LevelChunkSection>();
        for (var section : data.sectionData()) if (section.chunkSection() != null) sections.put(section.y(), section.chunkSection());
        var at = new BlockPos.MutableBlockPos();
        for (int y = low; y < low + count; y++) {
            var section = sections.get(y);
            for (int i = 0; i < 4096; i++) {
                int x = i & 15, z = i >> 4 & 15, up = i >> 8;
                blocks.putShort((short) (section == null ? 0 : Block.getId(section.getBlockState(x, up, z))));
                biomes.putShort((short) (section == null ? -1 : ids.getId(section.getBiome(x, up, z).value())));
                at.set(pos.getMinBlockX() + x, y * 16 + up, pos.getMinBlockZ() + z);
                sky.putByte((byte) (hasSky ? engine.getLayerListener(LightLayer.SKY).getLightValue(at) : 0));
                glow.putByte((byte) engine.getLayerListener(LightLayer.BLOCK).getLightValue(at));
            }
        }
        out.append(pos.x()).append(' ').append(pos.z()).append(" blocks=").append(blocks.hash()).append(" biomes=").append(biomes.hash())
            .append(" lit=").append(data.lightCorrect()).append(" sky=").append(sky.hash()).append(" glow=").append(glow.hash());
        for (var kind : List.of(Heightmap.Types.WORLD_SURFACE, Heightmap.Types.MOTION_BLOCKING, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, Heightmap.Types.OCEAN_FLOOR)) {
            Hasher h = hash();
            for (long word : data.heightmaps().getOrDefault(kind, new long[0])) h.putLong(word);
            out.append(' ').append(kind).append('=').append(h.hash());
        }
        var carried = data.blockEntities().stream().map(CompoundTag::toString).sorted().toList();
        out.append(" carried=").append(carried);
        for (String own : List.of("sections", "Heightmaps", "block_entities", "isLightOn")) tag.remove(own);
        out.append(" rest=").append(tag).append('\n');
    }

    private static Hasher hash() { return Hashing.md5().newHasher(); }
}
