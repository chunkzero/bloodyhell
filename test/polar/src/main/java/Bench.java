import net.hollowcube.polar.*;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.minestom.server.MinecraftServer;
import net.minestom.server.command.builder.arguments.minecraft.ArgumentBlockState;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.network.NetworkBuffer;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;

/** Turns Polar worlds into the plain dumps `aghastbench` reads and back, and times Polar on them. */
public final class Bench {
    public static void main(String[] args) throws Exception {
        MinecraftServer.init();
        switch (args[0]) {
            case "dump" -> dump(PolarReader.read(Files.readAllBytes(Path.of(args[1]))), Path.of(args[2]));
            case "pack" -> Files.write(Path.of(args[2]), PolarWriter.write(undump(Path.of(args[1]))));
            case "time" -> time(Path.of(args[1]));
            case "memory" -> memory(Path.of(args[1]));
            default -> throw new IllegalArgumentException(args[0]);
        }
        System.exit(0);
    }

    // The dump: sections, lowest section, biome names, then each chunk with 2 bytes for each block and biome cell.

    static void dump(PolarWorld world, Path to) throws IOException {
        var biomes = new LinkedHashMap<String, Integer>();
        for (var c : world.chunks()) for (var s : c.sections()) for (var b : s.biomePalette()) biomes.putIfAbsent(b, biomes.size());
        var unknown = new TreeSet<String>();
        try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(to)))) {
            out.writeInt(world.maxSection() - world.minSection() + 1);
            out.writeInt(world.minSection());
            out.writeInt(biomes.size());
            for (var b : biomes.keySet()) out.writeUTF(b);
            // A lobby comes with thousands of chunks of air around it.
            var chunks = world.chunks().stream().filter(c -> Arrays.stream(c.sections()).anyMatch(s -> s.blockPalette().length > 1)).toList();
            out.writeInt(chunks.size());
            for (var c : chunks) {
                out.writeInt(c.x());
                out.writeInt(c.z());
                for (var s : c.sections()) {
                    var ids = new int[s.blockPalette().length];
                    for (int i = 0; i < ids.length; i++) ids[i] = state(s.blockPalette()[i], unknown);
                    for (int i = 0; i < 4096; i++) out.writeShort(ids[ids.length > 1 ? s.blockData()[i] : 0]);
                    for (int i = 0; i < 64; i++) {
                        int cell = (i & 3) << 2 | (i >> 2 & 3) << 6 | (i >> 4) << 10;
                        out.writeShort(biomes.get(s.biomePalette()[s.biomePalette().length > 1 ? s.biomeData()[cell] : 0]));
                    }
                }
                var carried = c.blockEntities().stream().filter(e -> e.data() != null).toList();
                out.writeInt(carried.size());
                for (var e : carried) {
                    out.writeInt((e.y() - world.minSection() * 16) << 8 | (e.z() & 15) << 4 | e.x() & 15);
                    var nbt = NetworkBuffer.makeArray(b -> b.write(NetworkBuffer.NBT, e.data()));
                    out.writeInt(nbt.length);
                    out.write(nbt);
                }
            }
            System.out.println(chunks.size() + " chunks, unknown: " + unknown);
        }
    }

    static int state(String name, Set<String> unknown) {
        try {
            return ArgumentBlockState.staticParse(name.replaceFirst("^(minecraft:)?chain\\[", "iron_chain[")).stateId();
        } catch (Exception e) {
            unknown.add(name);
            var known = Block.fromKey(name.replaceAll("\\[.*", ""));
            return known == null ? Block.STONE.stateId() : known.stateId();
        }
    }

    static PolarWorld undump(Path from) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(from)))) {
            int count = in.readInt(), min = in.readInt();
            var biomes = new String[in.readInt()];
            for (int i = 0; i < biomes.length; i++) biomes[i] = in.readUTF();
            var chunks = new ArrayList<PolarChunk>();
            for (int n = in.readInt(); n > 0; n--) {
                int x = in.readInt(), z = in.readInt();
                var sections = new PolarSection[count];
                for (int s = 0; s < count; s++) {
                    var blocks = new ArrayList<String>();
                    var seen = new HashMap<Integer, Integer>();
                    var places = new int[4096];
                    for (int i = 0; i < 4096; i++) places[i] = seen.computeIfAbsent(in.readUnsignedShort(), id -> {
                        blocks.add(name(Block.fromStateId(id)));
                        return blocks.size() - 1;
                    });
                    var kinds = new ArrayList<String>();
                    var cells = new int[64];
                    for (int i = 0; i < 64; i++) {
                        var b = biomes[in.readUnsignedShort()];
                        if (!kinds.contains(b)) kinds.add(b);
                        cells[i] = kinds.indexOf(b);
                    }
                    var biome = new int[4096];
                    for (int i = 0; i < 4096; i++) biome[i] = cells[(i >> 2 & 3) | (i >> 6 & 3) << 2 | (i >> 10) << 4];
                    if (blocks.equals(List.of("minecraft:air")) && kinds.equals(List.of("minecraft:plains"))) sections[s] = new PolarSection();
                    else sections[s] = new PolarSection(blocks.toArray(String[]::new), blocks.size() > 1 ? places : null,
                        kinds.toArray(String[]::new), kinds.size() > 1 ? biome : null,
                        PolarSection.LightContent.MISSING, null, PolarSection.LightContent.MISSING, null);
                }
                var carried = new ArrayList<PolarChunk.BlockEntity>();
                for (int k = in.readInt(); k > 0; k--) {
                    int at = in.readInt();
                    var raw = in.readNBytes(in.readInt());
                    var nbt = (CompoundBinaryTag) NetworkBuffer.wrap(raw, 0, raw.length).read(NetworkBuffer.NBT);
                    carried.add(new PolarChunk.BlockEntity(at & 15, (at >> 8) + min * 16, at >> 4 & 15, null, nbt));
                }
                chunks.add(new PolarChunk(x, z, sections, carried, new int[32][], new byte[0]));
            }
            return new PolarWorld(PolarWorld.LATEST_VERSION, MinecraftServer.DATA_VERSION, PolarWorld.CompressionType.ZSTD,
                (byte) min, (byte) (min + count - 1), new byte[0], chunks);
        }
    }

    static String name(Block b) {
        if (b.properties().isEmpty()) return b.name();
        var out = new StringJoiner(",", b.name() + "[", "]");
        b.properties().forEach((k, v) -> out.add(k + "=" + v));
        return out.toString();
    }

    interface Work { void run() throws Exception; }

    /** The first time, as after a restart, and the middle of 30 once the JVM has compiled it. */
    static void show(String what, Work w) throws Exception {
        var all = new double[60];
        for (int i = 0; i < all.length; i++) {
            long t = System.nanoTime();
            w.run();
            all[i] = (System.nanoTime() - t) / 1e6;
        }
        var warm = Arrays.copyOfRange(all, 30, 60);
        Arrays.sort(warm);
        System.out.printf("%-12s first %9.2f ms, warm %9.2f ms%n", what, all[0], warm[15]);
    }

    static InstanceContainer instance() { return MinecraftServer.getInstanceManager().createInstanceContainer(); }

    static List<Chunk> loadAll(Path file) throws IOException {
        var loader = new PolarLoader(PolarReader.read(Files.readAllBytes(file)));
        var to = instance();
        var out = new ArrayList<Chunk>();
        for (var c : loader.world().chunks()) out.add(loader.loadChunk(to, c.x(), c.z()));
        return out;
    }

    static void time(Path file) throws Exception {
        System.out.println("size " + Files.size(file));
        var one = PolarReader.read(Files.readAllBytes(file)).chunks().stream().skip(3).findFirst().orElseThrow();
        show("full", () -> loadAll(file));
        show("streamed", () -> {
            try (var in = FileChannel.open(file)) { PolarLoader.streamLoad(instance(), in, Files.size(file), null, null, true).join(); }
        });
        show("one chunk", () -> new PolarLoader(PolarReader.read(Files.readAllBytes(file))).loadChunk(instance(), one.x(), one.z()));
        var copy = Files.createTempFile("bench", ".polar");
        Files.copy(file, copy, StandardCopyOption.REPLACE_EXISTING);
        var loader = new PolarLoader(copy);
        var chunk = loader.loadChunk(instance(), one.x(), one.z());
        var turn = new int[1];
        show("save", () -> {
            chunk.setBlock(5, 70, 5, turn[0]++ % 2 == 0 ? Block.GOLD_BLOCK : Block.DIAMOND_BLOCK);
            loader.saveChunk(chunk);
        });
        Files.delete(copy);
    }

    static long used() {
        for (int i = 0; i < 5; i++) System.gc();
        return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
    }

    static void memory(Path file) throws Exception {
        loadAll(file);
        long before = used();
        var loader = new PolarLoader(PolarReader.read(Files.readAllBytes(file)));
        long world = used();
        var to = instance();
        var chunks = new ArrayList<Chunk>();
        for (var c : loader.world().chunks()) chunks.add(loader.loadChunk(to, c.x(), c.z()));
        long all = used();
        System.out.printf("PolarWorld %.1f MB, its chunks in Minestom %.1f MB more (%d, %d)%n",
            (world - before) / 1e6, (all - world) / 1e6, chunks.size(), loader.world().chunks().size());
        for (var l : Files.readAllLines(Path.of("/proc/self/status"))) if (l.startsWith("VmHWM")) System.out.println(l);
    }
}
