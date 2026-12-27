import io.netty.channel.*;
import java.lang.reflect.*;
import java.net.InetSocketAddress;
import java.util.concurrent.CompletableFuture;
import net.minecraft.network.*;
import net.minecraft.network.protocol.*;
import net.minecraft.server.network.EventLoopGroupHolder;

/** Vanilla's own client connection (framing, compression, encryption, bundles, codecs), with packets handed to {@link #on}. */
abstract class Link extends Connection {
    protected final String host;
    protected final int port;
    protected Channel channel;
    /** Completes with the process exit code. */
    protected final CompletableFuture<Integer> done = new CompletableFuture<>();
    private Throwable fault;

    Link(String host, int port) {
        super(PacketFlow.CLIENTBOUND);
        this.host = host;
        this.port = port;
    }

    protected abstract void opened();

    protected abstract void on(Packet<?> packet);

    /** Runs once, after the connection is gone. The cause is null unless this side gave up. */
    protected abstract void closed(String reason, Throwable cause);

    int run() {
        open();
        return done.join();
    }

    void open() {
        connect(new InetSocketAddress(host, port), EventLoopGroupHolder.remote(false), this).addListener(result -> {
            if (!result.isSuccess()) closed("could not connect", result.cause());
        });
    }

    protected ServerConnectionDetails details() {
        return new ServerConnectionDetails(host, port, QueryProperties.EMPTY);
    }

    @Override public void channelActive(ChannelHandlerContext context) throws Exception {
        super.channelActive(context);
        channel = context.channel();
        opened();
    }

    @Override protected void channelRead0(ChannelHandlerContext context, Packet<?> packet) {
        if (channel.isOpen()) on(packet);
    }

    @Override public void exceptionCaught(ChannelHandlerContext context, Throwable cause) {
        // The real client also drops these few packet types instead of disconnecting.
        if (cause instanceof SkipPacketException) Peer.emit("warning", "message", "client skipped an undecodable packet", "error", Peer.causes(cause));
        else if (fault == null) fault = cause;
        super.exceptionCaught(context, cause);
    }

    @Override public void channelInactive(ChannelHandlerContext context) {
        super.channelInactive(context);
        var details = getDisconnectionDetails();
        closed(details == null ? "connection closed without a disconnect packet" : details.reason().getString(), fault);
    }

    /** The connection insists on a listener for each state, but packets never reach it. */
    static <T extends PacketListener> T listener(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            if (method.getName().equals("isAcceptingMessages")) return true;
            return method.isDefault() ? InvocationHandler.invokeDefault(proxy, method, args) : null;
        }));
    }
}
