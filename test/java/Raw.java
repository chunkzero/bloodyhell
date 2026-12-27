import io.netty.buffer.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.zip.*;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.*;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.*;
import net.minecraft.network.protocol.configuration.*;
import net.minecraft.network.protocol.game.*;
import net.minecraft.network.protocol.handshake.*;
import net.minecraft.network.protocol.login.*;
import net.minecraft.server.level.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.phys.Vec3;

/** A client with its own framing that looks at almost nothing: hundreds of them fit in one process, and it can send what no codec would. */
final class Raw implements AutoCloseable {
    private static final ProtocolInfo<?> PLAY_IN = Peer.play(true, Registries.vanilla()), PLAY_OUT = Peer.play(false, Registries.vanilla());
    private static final int LOGIN_COMPRESSION = 3, LOGIN_FINISHED = 2;
    private static final int SELECT_PACKS = id(ConfigurationProtocols.CLIENTBOUND, new ClientboundSelectKnownPacks(List.of()));
    private static final int FINISH = id(ConfigurationProtocols.CLIENTBOUND, ClientboundFinishConfigurationPacket.INSTANCE);
    private static final int KEEP_ALIVE = id(PLAY_IN, new ClientboundKeepAlivePacket(0));
    private static final int POSITION = id(PLAY_IN, new ClientboundPlayerPositionPacket(1, new PositionMoveRotation(Vec3.ZERO, Vec3.ZERO, 0, 0), Set.of()));

    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private volatile boolean compressed;
    final CountDownLatch playing = new CountDownLatch(1);
    volatile double x = 0.5, y = 1, z = 0.5;
    static final LongAdder received = new LongAdder();

    Raw(String host, int port) throws IOException {
        socket = new Socket(host, port);
        socket.setTcpNoDelay(true);
        socket.setSoTimeout(20_000);
        in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 1 << 16));
        out = socket.getOutputStream();
    }

    @Override public void close() throws IOException {
        socket.close();
    }

    /** A task whose failure is not lost. */
    private static Callable<Void> loud(Callable<Void> task) {
        return () -> {
            try {
                return task.call();
            } catch (Exception | Error e) {
                Peer.emit("warning", "message", e.toString());
                throw e;
            }
        };
    }

    private static int id(ProtocolInfo<?> protocol, Packet<?> packet) {
        return Unpooled.wrappedBuffer(Peer.write(protocol, packet)).readByte() & 127;
    }

    void send(ProtocolInfo<?> protocol, Packet<?> packet) throws IOException {
        frame(Peer.write(protocol, packet));
    }

    /** Never compresses, which the server has to accept. */
    void frame(byte[] packet) throws IOException {
        ByteBuf all = Unpooled.buffer(packet.length + 5);
        VarInt.write(all, packet.length + (compressed ? 1 : 0));
        if (compressed) all.writeByte(0);
        all.writeBytes(packet);
        bytes(ByteBufUtil.getBytes(all));
    }

    synchronized void bytes(byte[] bytes) throws IOException {
        out.write(bytes);
    }

    private int varint() throws IOException {
        int value = 0;
        for (int shift = 0; ; shift += 7) {
            byte b = in.readByte();
            received.increment();
            value |= (b & 127) << shift;
            if (b >= 0) return value;
        }
    }

    /** The next packet, or an empty one in place of any that is compressed. */
    private byte[] read() throws IOException {
        byte[] body = new byte[varint()];
        in.readFully(body);
        received.add(body.length);
        if (!compressed) return body;
        return body[0] == 0 ? Arrays.copyOfRange(body, 1, body.length) : new byte[0];
    }

    void hello(String name) throws IOException {
        send(HandshakeProtocols.SERVERBOUND, new ClientIntentionPacket(Peer.PROTOCOL, "localhost", socket.getPort(), ClientIntent.LOGIN));
        send(LoginProtocols.SERVERBOUND, new ServerboundHelloPacket(name, UUIDUtil.createOfflinePlayerUUID(name)));
    }

    void login(String name) throws IOException {
        hello(name);
        for (byte[] p; (p = read())[0] != LOGIN_FINISHED; ) if (p[0] != LOGIN_COMPRESSION) throw new IOException("not let in");
        send(LoginProtocols.SERVERBOUND, ServerboundLoginAcknowledgedPacket.INSTANCE);
        compressed = true;
        send(ConfigurationProtocols.SERVERBOUND, new ServerboundClientInformationPacket(new ClientInformation("en_us", 8, ChatVisiblity.FULL, true, 127, HumanoidArm.RIGHT, false, true, ParticleStatus.ALL)));
    }

    void configure() throws IOException {
        for (byte[] p; ; ) {
            p = read();
            if (p.length == 0) continue;
            if (p[0] == SELECT_PACKS) {
                p[0] = (byte) id(ConfigurationProtocols.SERVERBOUND, new ServerboundSelectKnownPacks(List.of()));
                frame(p);
            } else if (p[0] == FINISH) break;
        }
        send(ConfigurationProtocols.SERVERBOUND, ServerboundFinishConfigurationPacket.INSTANCE);
    }

    /** Takes what a playing client gets, until the connection ends. */
    void play() {
        try {
            for (byte[] p; ; ) {
                p = read();
                if (p.length == 0 || p[0] < 0) continue;
                if (p[0] == KEEP_ALIVE) {
                    p[0] = (byte) id(PLAY_OUT, new ServerboundKeepAlivePacket(0));
                    frame(p);
                } else if (p[0] == POSITION) {
                    var to = (ClientboundPlayerPositionPacket) PLAY_IN.codec().decode(Unpooled.wrappedBuffer(p));
                    Vec3 at = to.change().position();
                    x = at.x;
                    y = at.y;
                    z = at.z;
                    send(PLAY_OUT, new ServerboundAcceptTeleportationPacket(to.id(), x, y, z, 0, 0));
                    playing.countDown();
                }
            }
        } catch (IOException e) {
            playing.countDown();
        }
    }

    /** Pings the way 1.6 and 1.3 did. */
    static int legacy(String host, int port) throws IOException {
        for (byte[] ping : new byte[][] {{(byte) 0xfe, 1}, {(byte) 0xfe}}) {
            try (var raw = new Raw(host, port)) {
                raw.bytes(ping);
                int kind = raw.in.readUnsignedByte();
                byte[] text = new byte[raw.in.readUnsignedShort() * 2];
                raw.in.readFully(text);
                Peer.emit("legacy", "kind", kind, "text", new String(text, StandardCharsets.UTF_16BE).replace('\0', '|'), "ended", raw.in.read() < 0);
            }
        }
        return 0;
    }

    /** This many players walk in circles around the spawn, each saying something every ten seconds. */
    static int load(String host, int port, int players, int seconds) throws Exception {
        var alive = new AtomicInteger();
        var end = new CountDownLatch(1);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < players; i++) {
                int n = i;
                threads.submit(loud(() -> {
                    try (var raw = new Raw(host, port)) {
                        raw.login("Load" + n);
                        raw.configure();
                        Thread.startVirtualThread(raw::play);
                        raw.playing.await();
                        alive.incrementAndGet();
                        for (int tick = n; !end.await(50, TimeUnit.MILLISECONDS); tick++) {
                            double angle = tick * 0.02;
                            raw.send(PLAY_OUT, new ServerboundMovePlayerPacket.PosRot(new Vec3(Math.cos(angle) * 10, 1, Math.sin(angle) * 10), tick % 360, 0, true, false));
                            if (tick % 200 == 0) raw.send(PLAY_OUT, new ServerboundChatPacket("hello from " + n, java.time.Instant.now(), 0, Optional.empty(), new net.minecraft.network.chat.LastSeenMessagesTracker(20).generateAndApplyUpdate().update()));
                        }
                        alive.decrementAndGet();
                    }
                    return null;
                }));
                Thread.sleep(5);
            }
            Thread.sleep(3000);
            long before = received.sum();
            Thread.sleep(seconds * 1000L);
            Peer.emit("load", "players", players, "playing", alive.get(), "bytesPerSecond", (received.sum() - before) / seconds);
            end.countDown();
            int stayed = alive.get();
            return stayed == players ? 0 : 1;
        }
    }

    /** Sends random and damaged packets in every connection state. The samples are lines as `decode` reads them. */
    static int fuzz(String host, int port, int seconds, long seed) throws Exception {
        Map<String, List<byte[]>> samples = new HashMap<>();
        for (String line : new BufferedReader(new InputStreamReader(System.in)).lines().toList()) {
            String[] parts = line.trim().split(" ");
            if (parts.length == 3 && parts[1].equals("serverbound")) samples.computeIfAbsent(parts[0], _ -> new ArrayList<>()).add(HexFormat.of().parseHex(parts[2]));
        }
        String[] states = {"handshake", "status", "login", "configuration", "play", "play"};
        for (String state : states) if (!samples.containsKey(state)) throw new IllegalArgumentException("no samples for " + state);
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        var connections = new LongAdder();
        var packets = new LongAdder();
        var played = new LongAdder();
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int t = 0; t < 24; t++) {
                int n = t;
                threads.submit(loud(() -> {
                    var random = new Random(seed * 1000 + n);
                    for (int round = 0; System.nanoTime() < end; round++) {
                        String state = states[random.nextInt(states.length)];
                        connections.increment();
                        try (var raw = new Raw(host, port)) {
                            switch (state) {
                                case "handshake" -> { }
                                case "status" -> raw.send(HandshakeProtocols.SERVERBOUND, new ClientIntentionPacket(Peer.PROTOCOL, "localhost", port, ClientIntent.STATUS));
                                case "login" -> {
                                    if (random.nextBoolean()) raw.hello("F" + n + "_" + round);
                                    else raw.send(HandshakeProtocols.SERVERBOUND, new ClientIntentionPacket(Peer.PROTOCOL, "localhost", port, ClientIntent.LOGIN));
                                }
                                default -> {
                                    raw.login("F" + n + "_" + round);
                                    if (state.equals("play")) {
                                        raw.configure();
                                        Thread.startVirtualThread(raw::play);
                                        raw.playing.await();
                                        played.increment();
                                    }
                                }
                            }
                            for (int i = random.nextInt(400); i >= 0 && !raw.socket.isClosed(); i--) {
                                raw.mischief(random, samples.get(state));
                                packets.increment();
                                if (random.nextInt(50) == 0) Thread.sleep(random.nextInt(60));
                            }
                        } catch (IOException _) {
                            // Being thrown out is the right answer to most of this.
                        }
                    }
                    return null;
                }));
            }
        }
        Peer.emit("fuzzed", "connections", connections.sum(), "packets", packets.sum(), "played", played.sum());
        return new StatusLink(host, port, true).run();
    }

    private void mischief(Random random, List<byte[]> samples) throws IOException {
        byte[] packet = samples.get(random.nextInt(samples.size())).clone();
        switch (random.nextInt(40)) {
            case 0 -> {
                byte[] junk = new byte[random.nextInt(300)];
                random.nextBytes(junk);
                bytes(junk);
            }
            case 1 -> {
                // Claims another size than it has.
                ByteBuf inner = Unpooled.buffer();
                VarInt.write(inner, random.nextInt());
                var deflater = new Deflater();
                deflater.setInput(new byte[random.nextInt(1 << 20)]);
                deflater.finish();
                byte[] squeezed = new byte[4096];
                inner.writeBytes(squeezed, 0, deflater.deflate(squeezed));
                ByteBuf all = Unpooled.buffer();
                VarInt.write(all, inner.readableBytes());
                bytes(ByteBufUtil.getBytes(all.writeBytes(inner)));
            }
            case 2 -> {
                random.nextBytes(packet);
                frame(packet);
            }
            case 3, 4, 5, 6 -> {
                // Cut short, or with extreme numbers where a field may start.
                if (packet.length > 1 && random.nextBoolean()) packet = Arrays.copyOf(packet, 1 + random.nextInt(packet.length - 1));
                frame(packet);
            }
            case 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19 -> {
                byte[][] extremes = {{-1, -1, -1, -1, 7}, {-1, -1, -1, -1, 15}, {-128, -128, -128, -128, 8}, {127, -16, 0, 0, 0, 0, 0, 0}, {127, -8, 0, 0, 0, 0, 0, 0}, {-1, -1, -1, -1, -1, -1, -1, -1}, {127, -17, -1, -1, -1, -1, -1, -1}, {127, -1, -1, -1}, {-128, 0, 0, 0}, {0}};
                byte[] extreme = extremes[random.nextInt(extremes.length)];
                int at = packet.length > 1 ? 1 + random.nextInt(packet.length - 1) : 0;
                if (packet.length < at + extreme.length) packet = Arrays.copyOf(packet, at + extreme.length);
                System.arraycopy(extreme, 0, packet, at, extreme.length);
                frame(packet);
            }
            case 20, 21, 22, 23, 24, 25, 26, 27 -> {
                for (int i = random.nextInt(3); i >= 0 && packet.length > 1; i--) packet[1 + random.nextInt(packet.length - 1)] ^= (byte) (1 << random.nextInt(8));
                frame(packet);
            }
            default -> frame(packet);
        }
    }
}
