import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.ping.*;
import net.minecraft.network.protocol.status.*;

/** One server list ping. */
final class StatusLink extends Link {
    private final boolean oneShot;
    private ServerStatus status;
    private long pingSent;

    StatusLink(String host, int port, boolean oneShot) {
        super(host, port);
        this.oneShot = oneShot;
    }

    @Override protected void opened() {
        initiateServerboundStatusConnection(details(), listener(ClientStatusPacketListener.class));
        send(ServerboundStatusRequestPacket.INSTANCE);
    }

    @Override protected void on(Packet<?> packet) {
        switch (packet) {
            case ClientboundStatusResponsePacket p -> {
                if (status != null) throw new IllegalStateException("Received an unrequested status");
                status = p.status();
                pingSent = System.currentTimeMillis();
                send(new ServerboundPingRequestPacket(pingSent));
            }
            case ClientboundPongResponsePacket p -> {
                if (status == null || p.time() != pingSent) throw new IllegalStateException("Pong " + p.time() + " does not answer ping " + pingSent);
                JsonObject json = ServerStatus.CODEC.encodeStart(JsonOps.INSTANCE, status).getOrThrow().getAsJsonObject();
                if (json.remove("favicon") != null) json.addProperty("faviconBytes", status.favicon().orElseThrow().iconBytes().length);
                Peer.emit("status", "motd", status.description().getString(), "compatible", status.version().map(v -> v.protocol() == Peer.PROTOCOL).orElse(false),
                        "ping", System.currentTimeMillis() - pingSent, "response", json);
                done.complete(0);
                disconnect(Component.literal("finished"));
            }
            default -> throw new IllegalStateException("Unexpected " + packet.type());
        }
    }

    @Override protected void closed(String reason, Throwable cause) {
        if (done.isDone()) return;
        Peer.emit(oneShot ? "disconnected" : "error", "reason", reason, "error", cause == null ? null : Peer.causes(cause));
        done.complete(1);
    }
}
