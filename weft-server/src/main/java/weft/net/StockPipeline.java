package weft.net;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandler;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.handler.flow.FlowControlHandler;
import io.netty.handler.flush.FlushConsolidationHandler;
import io.netty.handler.timeout.ReadTimeoutHandler;
import io.netty.util.concurrent.SingleThreadEventExecutor;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.network.CipherEncoder;
import net.minecraft.network.CompressionEncoder;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketBundleUnpacker;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.RateKickingConnection;
import net.minecraft.network.Varint21LengthFieldPrepender;
import net.minecraft.util.profiling.jfr.JvmProfiler;

/**
 * Whether a connection still is what the server built, or a plugin has put something of its own into it. Fast paths that
 * write finished bytes go past the handlers that turn packets into bytes. That is only the same as before if nobody
 * else listens there.
 *
 * @param prepender  adds the length, everything written from here on is encrypted and flushed as usual
 * @param compressor null if packets are not compressed
 */
public record StockPipeline(PacketEncoder<?> encoder, ChannelHandlerContext prepender, @Nullable CompressionEncoder compressor, @Nullable ChannelHandlerContext compressorContext) {

    /** For benchmarks only: names of handlers to go past although they would see less than before. */
    private static final Set<String> IGNORED = Set.of(System.getProperty("weft.net.ignoreHandlers", "").split(","));

    /**
     * Whether the channel and its event loop are Netty's own. ProtocolLib replaces {@code Connection.channel} by a proxy
     * whose event loop looks at every task it is given, so such a channel must get every packet the way Paper does it.
     */
    public static boolean isStockChannel(final Channel channel) {
        return isNetty(channel.getClass()) && isNetty(channel.eventLoop().getClass()) && channel.eventLoop() instanceof SingleThreadEventExecutor;
    }

    /** Whether nobody has replaced the connection object, which sees every packet first. */
    static boolean isServerConnection(final Connection connection) {
        return connection.getClass() == Connection.class || connection.getClass() == RateKickingConnection.class;
    }

    private static boolean isNetty(final Class<?> type) {
        return type.getClassLoader() == Channel.class.getClassLoader() && type.getName().startsWith("io.netty.channel.");
    }

    /**
     * On the event loop of the channel.
     *
     * @param channel of the connection
     * @return null unless the connection is in the play phase and all handlers that see outgoing data are the server's
     *     own, in the order in which the server adds them
     */
    @Nullable
    public static StockPipeline inspect(final Connection connection, final Channel channel) {
        if (!isNetty(channel.getClass()) || !isNetty(channel.eventLoop().getClass())) {
            return null; // replaced since the packet was sent
        }
        ChannelHandlerContext prepender = null;
        CompressionEncoder compressor = null;
        ChannelHandlerContext compressorContext = null;
        PacketEncoder<?> encoder = null;
        PacketBundleUnpacker unpacker = null;
        for (final Map.Entry<String, ChannelHandler> entry : channel.pipeline()) { // from the socket to the packets
            final ChannelHandler handler = entry.getValue();
            if (!(handler instanceof ChannelOutboundHandler)) {
                continue;
            }
            final Class<?> type = handler.getClass();
            final boolean expected;
            if (prepender == null) {
                if (type == Varint21LengthFieldPrepender.class) {
                    prepender = channel.pipeline().context(handler);
                    continue;
                }
                expected = type == FlushConsolidationHandler.class || type == ReadTimeoutHandler.class || type == FlowControlHandler.class || type == CipherEncoder.class;
            } else if (encoder == null) {
                if (type == PacketEncoder.class) {
                    encoder = (PacketEncoder<?>) handler;
                    continue;
                }
                expected = type == CompressionEncoder.class && compressor == null;
                if (expected) {
                    compressor = (CompressionEncoder) handler;
                    compressorContext = channel.pipeline().context(handler);
                }
            } else {
                expected = type == PacketBundleUnpacker.class && unpacker == null || isHackfix(type);
                if (type == PacketBundleUnpacker.class) {
                    unpacker = (PacketBundleUnpacker) handler;
                }
            }
            if (!expected && !IGNORED.contains(entry.getKey())) {
                return null;
            }
        }
        // The server's own classes may have been given a codec that is not the server's.
        if (encoder == null || encoder.weft$protocolInfo() != connection.weft$playProtocol || encoder.weft$protocolInfo().id() != ConnectionProtocol.PLAY
            || unpacker != null && unpacker.weft$bundlerInfo() != encoder.weft$protocolInfo().bundlerInfo()
            || encoder.weft$reportsPackets() || JvmProfiler.INSTANCE.isRunning()) {
            return null;
        }
        return new StockPipeline(encoder, prepender, compressor, compressorContext);
    }

    /** The handler that does nothing in {@link Connection#configurePacketHandler}. */
    private static boolean isHackfix(final Class<?> type) {
        return type.getSuperclass() == ChannelOutboundHandlerAdapter.class && type.getNestHost() == Connection.class;
    }

    /** Packets of at least this many bytes are compressed, -1: none. */
    public int threshold() {
        return this.compressor == null ? -1 : this.compressor.getThreshold();
    }
}
