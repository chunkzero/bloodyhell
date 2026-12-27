import com.google.gson.*;
import io.netty.buffer.*;
import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.*;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.configuration.*;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.handshake.HandshakeProtocols;
import net.minecraft.network.protocol.login.LoginProtocols;
import net.minecraft.network.protocol.status.StatusProtocols;
import net.minecraft.server.Bootstrap;

/** Judges a server with Mojang's own packet codecs. See README.md for the modes and formats. */
public final class Peer {
    static final int PROTOCOL = 779;
    /** Kept from before the vanilla bootstrap, which redirects System.out to its logger. */
    private static final PrintStream OUT = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeSpecialFloatingPointValues().create();
    private static final GameProtocols.Context FULL_ACCESS = new GameProtocols.Context() {
        @Override public boolean hasInfiniteMaterials() { return true; }
        @Override public boolean canUseCommandBlocks() { return true; }
    };

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        if (SharedConstants.getCurrentVersion().protocolVersion() != PROTOCOL) throw new IllegalStateException("Expected the 26.4.1 server classes");
        String mode = args.length == 0 ? "" : args[0];
        int code = switch (args.length > 3 ? mode : mode + args.length) {
            case "decode1" -> decode();
            case "bot3", "bot" -> new Bot(host(args[1]), port(args[1]), args[2], options(args)).run();
            case "anvil3", "anvil" -> Anvil.run(args);
            case "status2" -> new StatusLink(host(args[1]), port(args[1]), true).run();
            case "legacy2" -> Raw.legacy(host(args[1]), port(args[1]));
            case "sessions2" -> Accounts.serve(port(args[1]));
            case "load" -> Raw.load(host(args[1]), port(args[1]), Integer.parseInt(args[2]), Integer.parseInt(args[3]));
            case "fuzz" -> Raw.fuzz(host(args[1]), port(args[1]), Integer.parseInt(args[2]), Long.parseLong(args[3]));
            default -> {
                System.err.println("usage: run.sh decode | bot <host:port> <name> [option=value ...] | status <host:port> | legacy <host:port>"
                        + " | sessions <host:port> | load <host:port> <players> <seconds> | fuzz <host:port> <seconds> <seed>"
                        + " | anvil <folder> entities|<lowest section> <sections> <sky>");
                yield 2;
            }
        };
        OUT.flush();
        // Skips the shutdown hooks of vanilla's thread pools; nothing here needs them.
        Runtime.getRuntime().halt(code);
    }

    private static Map<String, String> options(String[] args) {
        Map<String, String> options = new HashMap<>();
        for (String arg : Arrays.copyOfRange(args, 3, args.length)) options.put(arg.substring(0, arg.indexOf('=')), arg.substring(arg.indexOf('=') + 1));
        return options;
    }

    private static String host(String address) {
        return address.substring(0, address.lastIndexOf(':'));
    }

    private static int port(String address) {
        return Integer.parseInt(address.substring(address.lastIndexOf(':') + 1));
    }

    /** Prints one JSON object on one line. Fields are key, value pairs; null values are left out. */
    static synchronized void emit(String event, Object... fields) {
        JsonObject line = new JsonObject();
        line.addProperty("event", event);
        for (int i = 0; i < fields.length; i += 2)
            if (fields[i + 1] != null) line.add((String) fields[i], GSON.toJsonTree(fields[i + 1]));
        OUT.println(GSON.toJson(line));
    }

    static ProtocolInfo<?> play(boolean clientbound, RegistryAccess registries) {
        var buffers = RegistryFriendlyByteBuf.decorator(registries);
        return clientbound ? GameProtocols.CLIENTBOUND_TEMPLATE.bind(buffers) : GameProtocols.SERVERBOUND_TEMPLATE.bind(buffers, FULL_ACCESS);
    }

    private static int decode() throws IOException {
        RegistryAccess.Frozen registries = Registries.vanilla();
        Registries received = new Registries();
        int failed = 0;
        var in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        for (String line; (line = in.readLine()) != null; ) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] parts = line.trim().split("\\s+");
            String label = parts[0];
            try {
                if (parts.length != 3) throw new IllegalArgumentException("expected: <state> <clientbound|serverbound> <hex>");
                label = parts[0] + " " + parts[1];
                byte[] bytes = HexFormat.of().parseHex(parts[2]);
                var protocol = protocol(parts[0], parts[1], registries);
                Packet<?> packet = read(protocol, bytes);
                label += " " + packet.type().id();
                byte[] again = write(protocol, packet);
                if (Arrays.equals(bytes, again)) OUT.println("ok " + label + " " + describe(packet));
                else if (sameBytesReordered(bytes, again)) OUT.println("ok-reordered " + label + " " + describe(packet));
                else {
                    failed++;
                    OUT.println("mismatch " + label + " sent=" + parts[2] + " vanilla=" + HexFormat.of().formatHex(again) + " " + describe(packet));
                }
                // A capture that carries its own registries is judged with those, not with vanilla's.
                switch (packet) {
                    case ClientboundSelectKnownPacks p -> received.select(p.knownPacks());
                    case ClientboundRegistryDataPacket p -> received.add(p);
                    case ClientboundUpdateTagsPacket p when parts[0].equals("configuration") -> received.add(p);
                    case ClientboundFinishConfigurationPacket _ -> {
                        registries = received.build(registries);
                        received = new Registries();
                    }
                    default -> { }
                }
            } catch (Exception e) {
                failed++;
                OUT.println("error " + label + " " + causes(e));
            }
        }
        return failed == 0 ? 0 : 1;
    }

    private static ProtocolInfo<?> protocol(String state, String direction, RegistryAccess registries) {
        boolean clientbound = switch (direction) {
            case "clientbound" -> true;
            case "serverbound" -> false;
            default -> throw new IllegalArgumentException("unknown direction " + direction);
        };
        return switch (state) {
            case "handshake", "handshaking" -> {
                if (clientbound) throw new IllegalArgumentException("handshake has no clientbound packets");
                yield HandshakeProtocols.SERVERBOUND;
            }
            case "status" -> clientbound ? StatusProtocols.CLIENTBOUND : StatusProtocols.SERVERBOUND;
            case "login" -> clientbound ? LoginProtocols.CLIENTBOUND : LoginProtocols.SERVERBOUND;
            case "configuration" -> clientbound ? ConfigurationProtocols.CLIENTBOUND : ConfigurationProtocols.SERVERBOUND;
            case "play" -> play(clientbound, registries);
            default -> throw new IllegalArgumentException("unknown state " + state);
        };
    }

    private static Packet<?> read(ProtocolInfo<?> protocol, byte[] bytes) {
        ByteBuf in = Unpooled.wrappedBuffer(bytes);
        Packet<?> packet = protocol.codec().decode(in);
        if (in.isReadable()) throw new IllegalArgumentException(in.readableBytes() + " bytes left over after " + packet.type().id());
        return packet;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static byte[] write(ProtocolInfo<?> protocol, Packet<?> packet) {
        ByteBuf out = Unpooled.buffer();
        ((ProtocolInfo) protocol).codec().encode(out, packet);
        return ByteBufUtil.getBytes(out);
    }

    /** Vanilla writes tags and NBT compounds from hash maps, so their order carries no meaning. */
    private static boolean sameBytesReordered(byte[] a, byte[] b) {
        byte[] x = a.clone(), y = b.clone();
        Arrays.sort(x);
        Arrays.sort(y);
        return Arrays.equals(x, y);
    }

    static String causes(Throwable error) {
        StringBuilder text = new StringBuilder(error.toString());
        for (Throwable cause = error.getCause(); cause != null; cause = cause.getCause())
            if (text.indexOf(cause.toString()) < 0) text.append(" <- ").append(cause);
        return text.toString().replaceAll("\\s*\\R\\s*", " | ");
    }

    /** Lists a packet's fields, because many vanilla packets have no useful toString. */
    static String describe(Object packet) { return describe(packet, 0); }

    private static String describe(Object packet, int depth) {
        StringJoiner text = new StringJoiner(", ", packet.getClass().getSimpleName() + "{", "}");
        if (packet instanceof Optional<?> some) return describe(some.get(), depth);
        for (Class<?> type = packet.getClass(); type != Object.class; type = type.getSuperclass())
            for (Field field : type.getDeclaredFields())
                if (!Modifier.isStatic(field.getModifiers())) text.add(field.getName() + "=" + show(field(packet, type, field.getName()), depth));
        return text.toString().replaceAll("\\s*\\R\\s*", " | ");
    }

    private static String show(Object value, int depth) {
        if (value instanceof ParticleType<?> kind) return String.valueOf(BuiltInRegistries.PARTICLE_TYPE.getKey(kind));
        String text = value instanceof byte[] bytes ? "0x" + HexFormat.of().formatHex(bytes) : depth < 2 && isOpaque(value) ? describe(value, depth + 1) : String.valueOf(value);
        return text.length() <= 400 ? text : text.substring(0, 400) + "...(" + text.length() + " chars)";
    }

    /** Whether a part of a packet can't describe itself. */
    private static boolean isOpaque(Object value) {
        if (value instanceof Optional<?> some) return some.isPresent() && isOpaque(some.get());
        try {
            return value != null && value.getClass().getName().startsWith("net.minecraft.") && value.getClass().getMethod("toString").getDeclaringClass() == Object.class;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    static Object field(Object owner, Class<?> type, String name) {
        try {
            Field field = type.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(owner);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
