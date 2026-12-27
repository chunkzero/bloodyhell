package bench;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.zip.Inflater;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.PacketRegistry;
import net.minestom.server.network.packet.PacketVanilla;
import net.minestom.server.network.packet.client.ClientPacket;
import net.minestom.server.network.packet.client.common.*;
import net.minestom.server.network.packet.client.configuration.*;
import net.minestom.server.network.packet.client.handshake.ClientHandshakePacket;
import net.minestom.server.network.packet.client.login.*;
import net.minestom.server.network.packet.client.play.*;
import net.minestom.server.network.packet.server.common.*;
import net.minestom.server.network.packet.server.configuration.*;
import net.minestom.server.network.packet.server.login.*;
import net.minestom.server.network.packet.server.play.*;
import net.minestom.server.network.player.ClientSettings;

/**
 * Players who walk around, for either server. They count what they are told of each other, and measure how long it takes
 * until one sees another move. Both numbers are taken outside the server, so they mean the same for each.
 *
 * <p>{@code Bots COUNT THREADS}. Prints {@code READY} once everyone is in, then a line each second.
 */
public final class Bots {
    /** The first few stand still but for a hop now and then, which the last one times. */
    private static final int HOPPERS = 8;
    /** Blocks in 50 ms at walking speed. */
    private static final double STEP = 0.2158;
    private static final long TURN = 50_000_000;

    private static final LongAdder moves = new LongAdder(), packets = new LongAdder(), bytes = new LongAdder(), chunks = new LongAdder();
    private static final AtomicInteger spawned = new AtomicInteger();
    private static final ConcurrentLinkedQueue<Long> delays = new ConcurrentLinkedQueue<>();
    private static final int[] hopperIds = new int[HOPPERS];
    private static final long[] hopped = new long[HOPPERS];
    private static volatile boolean walking;

    // A player's packets that are told apart by number, because decoding all of them would need more cores than the server.
    private static final PacketRegistry<?> PLAY = PacketVanilla.SERVER_PACKET_PARSER.stateRegistry(ConnectionState.PLAY);
    private static final int MOVE = id(EntityPositionPacket.class), MOVE_TURN = id(EntityPositionAndRotationPacket.class);
    private static final int SYNC = id(EntityPositionSyncPacket.class), TELEPORT = id(EntityTeleportPacket.class);
    private static final int KEEP_ALIVE = id(KeepAlivePacket.class), PING = id(PingPacket.class), JOIN = id(JoinGamePacket.class);
    private static final int PLACE = id(PlayerPositionAndLookPacket.class), BATCH = id(ChunkBatchFinishedPacket.class);
    private static final int KICK = id(DisconnectPacket.class);

    private static int id(Class<?> packet) { return PLAY.packetInfo(packet).id(); }

    public static void main(String[] args) throws Exception {
        int count = Integer.parseInt(args[0]), threads = Integer.parseInt(args[1]);
        var loops = new Loop[threads];
        for (int i = 0; i < threads; i++) loops[i] = new Loop();
        for (var loop : loops) loop.start();
        for (int i = 0; i < count; i++) {
            loops[i % threads].joining.add(new Bot(i, count));
            loops[i % threads].selector.wakeup();
            // A few at a time, or the test would be about logging in.
            while (spawned.get() < i - 20) Thread.sleep(1);
            Thread.sleep(5);
        }
        while (spawned.get() < count) Thread.sleep(10);
        walking = true;
        System.out.println("READY");
        long last = System.nanoTime();
        while (true) {
            Thread.sleep(1000);
            long now = System.nanoTime();
            var line = new StringBuilder("BOTS {\"seconds\":").append((now - last) / 1e9);
            last = now;
            line.append(",\"moves\":").append(moves.sumThenReset()).append(",\"packets\":").append(packets.sumThenReset());
            line.append(",\"bytes\":").append(bytes.sumThenReset()).append(",\"chunks\":").append(chunks.sumThenReset()).append(",\"delays\":[");
            for (Long d; (d = delays.poll()) != null; ) line.append(line.charAt(line.length() - 1) == '[' ? "" : ",").append(d / 1000);
            System.out.println(line.append("]}"));
        }
    }

    private static final class Loop extends Thread {
        final Selector selector = Selector.open();
        final ConcurrentLinkedQueue<Bot> joining = new ConcurrentLinkedQueue<>();
        final java.util.ArrayList<Bot> bots = new java.util.ArrayList<>();

        Loop() throws IOException {}

        @Override public void run() {
            try {
                while (true) {
                    selector.select(1);
                    for (Bot b; (b = joining.poll()) != null; bots.add(b)) b.open(selector);
                    var ready = selector.selectedKeys();
                    for (var key : ready) ((Bot) key.attachment()).read();
                    ready.clear();
                    if (!walking) continue;
                    long now = System.nanoTime();
                    for (var bot : bots) bot.act(now);
                }
            } catch (Throwable e) {
                e.printStackTrace();
                System.exit(1);
            }
        }
    }

    private static final class Bot {
        final int number;
        final boolean watcher;
        final double share;
        final ByteBuffer input = ByteBuffer.allocate(4 << 20);
        SocketChannel channel;
        ConnectionState state = ConnectionState.HANDSHAKE;
        boolean packed, in;
        double x, z, heading;
        long due;
        int step;

        Bot(int number, int count) {
            this.number = number;
            watcher = number == count - 1;
            share = (double) number / count;
        }

        void open(Selector selector) throws IOException {
            channel = SocketChannel.open(new InetSocketAddress("127.0.0.1", 25590));
            channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
            channel.configureBlocking(false);
            channel.register(selector, SelectionKey.OP_READ, this);
            send(new ClientHandshakePacket(MinecraftServer.PROTOCOL_VERSION, "localhost", 25590, ClientHandshakePacket.Intent.LOGIN));
            state = ConnectionState.LOGIN;
            send(new ClientLoginStartPacket("bot" + number, new UUID(7, number + 1)));
        }

        /** Everyone moves at a moment of their own, 20 times a second, like clients that know nothing of each other. */
        void act(long now) throws IOException {
            if (due == 0) due = now + (long) (share * TURN);
            if (now < due) return;
            step++;
            if (number < HOPPERS) {
                // At any distance from a tick.
                due = now + ThreadLocalRandom.current().nextLong(6 * TURN, 12 * TURN);
                x += step % 2 == 0 ? 0.5 : -0.5;
                hopped[number] = now;
            } else {
                due = Math.max(due + TURN, now - TURN);
                if (step % 40 == 0) heading += 1 + number % 3;
                x += Math.cos(heading) * STEP;
                z += Math.sin(heading) * STEP;
                if (Math.abs(x) > 60 || Math.abs(z) > 60) {
                    x = Math.clamp(x, -60, 60);
                    z = Math.clamp(z, -60, 60);
                    heading += Math.PI * 0.7;
                }
            }
            send(new ClientPlayerPositionAndRotationPacket(new Pos(x, -60, z, (float) (Math.toDegrees(heading) % 180), 0), true, false));
        }

        @SuppressWarnings("unchecked")
        void send(ClientPacket packet) throws IOException {
            var info = ((PacketRegistry<ClientPacket>) PacketVanilla.CLIENT_PACKET_PARSER.stateRegistry(state)).packetInfo(packet.getClass());
            byte[] body = NetworkBuffer.makeArray(b -> {
                if (packed) b.write(NetworkBuffer.VAR_INT, 0);
                b.write(NetworkBuffer.VAR_INT, info.id());
                b.write(info.serializer(), packet);
            });
            var out = ByteBuffer.wrap(NetworkBuffer.makeArray(b -> {
                b.write(NetworkBuffer.VAR_INT, body.length);
                b.write(NetworkBuffer.RAW_BYTES, body);
            }));
            while (out.hasRemaining()) channel.write(out);
        }

        void read() throws Exception {
            int n = channel.read(input);
            if (n < 0) throw new IOException("bot" + number + " was cut off");
            bytes.add(n);
            input.flip();
            int seen = 0, moved = 0;
            while (true) {
                input.mark();
                int size = varint();
                if (size < 0 || input.remaining() < size) break;
                int end = input.position() + size;
                int whole = packed ? varint() : 0;
                seen++;
                // Compressed packets while playing are chunks and the like, which nobody has to answer.
                if (state != ConnectionState.PLAY) greet(whole, end);
                else if (whole == 0) moved += play(varint(), end);
                else chunks.increment();
                input.position(end);
            }
            input.reset();
            input.compact();
            packets.add(seen);
            moves.add(moved);
        }

        /** -1 if it isn't all there. */
        int varint() {
            int value = 0;
            for (int shift = 0; shift < 35; shift += 7) {
                if (!input.hasRemaining()) return -1;
                int b = input.get();
                value |= (b & 127) << shift;
                if (b >= 0) return value;
            }
            throw new IllegalStateException("a varint without an end");
        }

        NetworkBuffer rest(int end) { return NetworkBuffer.wrap(input.array(), input.position(), end); }

        int play(int id, int end) throws IOException {
            if (id == MOVE || id == MOVE_TURN || id == SYNC || id == TELEPORT) {
                if (watcher && (id == MOVE || id == MOVE_TURN)) time(varint());
                return 1;
            }
            if (id == KEEP_ALIVE) send(new ClientKeepAlivePacket(((KeepAlivePacket) PLAY.create(id, rest(end))).id()));
            else if (id == PING) send(new ClientPongPacket(((PingPacket) PLAY.create(id, rest(end))).id()));
            else if (id == BATCH) send(new ClientChunkBatchReceivedPacket(16f));
            else if (id == JOIN && number < HOPPERS) hopperIds[number] = ((JoinGamePacket) PLAY.create(id, rest(end))).entityId();
            else if (id == KICK) throw new IOException("bot" + number + " was kicked: " + PLAY.create(id, rest(end)));
            else if (id == PLACE) {
                var place = (PlayerPositionAndLookPacket) PLAY.create(id, rest(end));
                x = place.position().x();
                z = place.position().z();
                send(new ClientTeleportConfirmPacket(place.teleportId(), new Pos(place.position(), place.yaw(), place.pitch())));
                if (!in) {
                    send(new ClientPlayerLoadedPacket());
                    in = true;
                    spawned.incrementAndGet();
                }
            }
            return 0;
        }

        void time(int entity) {
            for (int i = 0; i < HOPPERS; i++) {
                if (hopperIds[i] != entity || hopped[i] == 0) continue;
                delays.add(System.nanoTime() - hopped[i]);
                hopped[i] = 0;
            }
        }

        void greet(int whole, int end) throws Exception {
            var body = rest(end);
            if (whole > 0) {
                var inflater = new Inflater();
                inflater.setInput(input.array(), input.position(), end - input.position());
                var plain = new byte[whole];
                for (int at = 0; at < whole; ) at += inflater.inflate(plain, at, whole - at);
                inflater.end();
                body = NetworkBuffer.wrap(plain, 0, whole);
            }
            int id = body.read(NetworkBuffer.VAR_INT);
            var registry = PacketVanilla.SERVER_PACKET_PARSER.stateRegistry(state);
            var type = registry.packetInfo(id).packetClass();
            if (type == LoginSuccessPacket.class) {
                send(new ClientLoginAcknowledgedPacket());
                // Both servers compress, and since 26.4 that starts here.
                packed = true;
                state = ConnectionState.CONFIGURATION;
                send(new ClientSettingsPacket(ClientSettings.DEFAULT));
            } else if (type == SelectKnownPacksPacket.class) {
                // Minestom asks before it is ready for the answer, and loses one that comes faster than any network.
                Thread.sleep(5);
                send(new ClientSelectKnownPacksPacket(List.of(SelectKnownPacksPacket.MINECRAFT_CORE)));
            } else if (type == KeepAlivePacket.class) send(new ClientKeepAlivePacket(((KeepAlivePacket) registry.create(id, body)).id()));
            else if (type == PingPacket.class) send(new ClientPongPacket(((PingPacket) registry.create(id, body)).id()));
            else if (type == FinishConfigurationPacket.class) {
                send(new ClientFinishConfigurationPacket());
                state = ConnectionState.PLAY;
            } else if (type == DisconnectPacket.class || type == LoginDisconnectPacket.class)
                throw new IOException("bot" + number + " was refused: " + registry.create(id, body));
        }
    }
}
