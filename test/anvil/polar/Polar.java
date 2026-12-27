import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.IntFunction;
import net.hollowcube.polar.*;
import net.minestom.server.MinecraftServer;
import net.minestom.server.instance.block.Block;

/**
 * Polar worlds with Polar's own library. `make WORLD FILE` converts an Anvil world, and `dump FILE` prints a line for each
 * section, with hashes of its blocks, biomes and light, `.*` for light it doesn't know, and one for all block entities.
 */
final class Polar {
    public static void main(String[] args) throws Exception {
        MinecraftServer.init();
        if (args[0].equals("make")) Files.write(Path.of(args[2]), PolarWriter.write(AnvilPolar.anvilToPolar(Path.of(args[1]))));
        else dump(PolarReader.read(Files.readAllBytes(Path.of(args[1]))));
        System.exit(0);
    }

    private static void dump(PolarWorld world) throws Exception {
        var out = new StringBuilder();
        for (var chunk : world.chunks()) {
            for (int i = 0; i < chunk.sections().length; i++) {
                var s = chunk.sections()[i];
                String[] blocks = s.blockPalette(), biomes = s.biomePalette();
                int[] states = Arrays.stream(blocks).mapToInt(b -> Block.fromState(b).stateId()).toArray();
                out.append(chunk.x()).append(' ').append(chunk.z()).append(' ').append(i)
                    .append(' ').append(hash(at -> "" + states[blocks.length > 1 ? s.blockData()[at] : 0]))
                    .append(' ').append(hash(at -> biomes[biomes.length > 1 ? s.biomeData()[at] : 0]))
                    .append(' ').append(light(s.skyLightContent(), s.skyLight())).append(' ').append(light(s.blockLightContent(), s.blockLight())).append('\n');
            }
            var entities = new TreeSet<String>();
            for (var e : chunk.blockEntities()) if (e.data() != null && !e.data().isEmpty()) entities.add(e.x() + "/" + e.y() + "/" + e.z() + "=" + new TreeSet<>(e.data().keySet()));
            out.append(chunk.x()).append(' ').append(chunk.z()).append(' ').append(entities.toString().replaceAll("[\\[\\] ]", "")).append('\n');
        }
        System.out.print(out);
        System.out.flush();
    }

    private static String light(PolarSection.LightContent what, byte[] cells) throws Exception {
        return switch (what) {
            case MISSING -> ".*";
            case EMPTY -> hash(at -> "0");
            case FULL -> hash(at -> "15");
            case PRESENT -> hash(at -> "" + (cells[at >> 1] >> (at & 1) * 4 & 15));
        };
    }

    private static String hash(IntFunction<String> word) throws Exception {
        var all = new ByteArrayOutputStream();
        for (int at = 0; at < 4096; at++) all.writeBytes((word.apply(at) + " ").getBytes(StandardCharsets.UTF_8));
        return String.format("%032x", new BigInteger(1, MessageDigest.getInstance("MD5").digest(all.toByteArray())));
    }
}
