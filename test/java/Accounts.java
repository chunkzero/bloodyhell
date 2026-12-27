import com.google.gson.*;
import com.sun.net.httpserver.*;
import io.netty.buffer.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.FriendlyByteBuf;

/** Stands in for what vouches for a player: Mojang's session service, and the proxies that forward one. Nothing here leaves this machine. */
final class Accounts {
    /** Speaks like the session service: a client says which server it joins, and that server asks whether it did. */
    static int serve(int port) throws Exception {
        Map<String, String> joined = new ConcurrentHashMap<>();
        var server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        server.createContext("/join", http -> {
            String[] claim = new String(http.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).split(" ");
            joined.put(claim[0], claim[1]);
            answer(http, 204, null);
        });
        server.createContext("/hasJoined", http -> {
            Map<String, String> query = new HashMap<>();
            for (String pair : http.getRequestURI().getQuery().split("&")) query.put(pair.split("=")[0], pair.split("=")[1]);
            String name = query.get("username");
            boolean good = query.get("serverId").equals(joined.remove(name));
            Peer.emit("checked", "name", name, "good", good);
            // The service may take its time; the server's other players must not notice.
            try { Thread.sleep(500); } catch (InterruptedException _) { }
            answer(http, good ? 200 : 204, good ? profile(name) : null);
        });
        server.start();
        Peer.emit("serving");
        while (System.in.read() >= 0) { }
        return 0;
    }

    private static void answer(HttpExchange http, int status, JsonElement body) throws java.io.IOException {
        byte[] bytes = body == null ? new byte[0] : body.toString().getBytes(StandardCharsets.UTF_8);
        http.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) http.getResponseBody().write(bytes);
        http.close();
    }

    static void join(String service, String name, String server) {
        try (var client = HttpClient.newHttpClient()) {
            client.send(HttpRequest.newBuilder(URI.create(service + "/join")).POST(HttpRequest.BodyPublishers.ofString(name + " " + server)).build(), HttpResponse.BodyHandlers.discarding());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The account a name has here. It differs from the offline one, so that a test can tell. */
    static UUID id(String name) {
        return UUID.nameUUIDFromBytes(("account " + name).getBytes(StandardCharsets.UTF_8));
    }

    private static JsonObject profile(String name) {
        JsonObject profile = new JsonObject();
        profile.addProperty("id", id(name).toString().replace("-", ""));
        profile.addProperty("name", name);
        profile.add("properties", properties());
        return profile;
    }

    private static JsonArray properties(String... more) {
        JsonArray all = new JsonArray();
        String[] pairs = Arrays.copyOf(new String[] {"textures", "c2tpbg=="}, 2 + more.length);
        System.arraycopy(more, 0, pairs, 2, more.length);
        for (int i = 0; i < pairs.length; i += 2) {
            JsonObject one = new JsonObject();
            one.addProperty("name", pairs[i]);
            one.addProperty("value", pairs[i + 1]);
            one.addProperty("signature", "c2lnbmVk");
            all.add(one);
        }
        return all;
    }

    /** The host a BungeeCord proxy with BungeeGuard writes into the handshake. */
    static String bungee(String host, String name, String token) {
        return String.join("\0", host, "10.1.2.3", id(name).toString().replace("-", ""), properties("bungeeguard-token", token).toString());
    }

    /** What Velocity answers to a server that asks who is joining. */
    static byte[] velocity(String name, String secret) {
        try {
            var body = new FriendlyByteBuf(Unpooled.buffer());
            body.writeVarInt(1).writeUtf("10.1.2.3");
            UUIDUtil.STREAM_CODEC.encode(body, id(name));
            body.writeUtf(name);
            body.writeVarInt(1).writeUtf("textures").writeUtf("c2tpbg==").writeBoolean(false);
            byte[] bytes = ByteBufUtil.getBytes(body);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] signature = mac.doFinal(bytes), all = Arrays.copyOf(signature, 32 + bytes.length);
            System.arraycopy(bytes, 0, all, 32, bytes.length);
            return all;
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A PROXY header, version 2, for a client at this IPv4 address. */
    static ByteBuf proxyHeader(String address) {
        try {
            return Unpooled.buffer().writeBytes(HexFormat.of().parseHex("0d0a0d0a000d0a515549540a2111000c")).writeBytes(InetAddress.getByName(address).getAddress())
                    .writeBytes(new byte[] {127, 0, 0, 1}).writeShort(50000).writeShort(25565);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException(e);
        }
    }
}
