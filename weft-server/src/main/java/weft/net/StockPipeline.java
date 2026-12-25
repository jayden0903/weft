package weft.net;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.handler.timeout.ReadTimeoutHandler;
import io.netty.util.concurrent.SingleThreadEventExecutor;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.network.CipherEncoder;
import net.minecraft.network.CompressionEncoder;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketBundleUnpacker;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RateKickingConnection;
import net.minecraft.network.Varint21LengthFieldPrepender;
import net.minecraft.util.profiling.jfr.JvmProfiler;

/**
 * Who sees what the server sends to one connection: only what the server built, or also something that a plugin has put
 * into the pipeline. Fast paths that write finished bytes go past the handlers that turn packets into bytes. That is only
 * the same as before if nobody else listens there.
 *
 * <p>On the event loop only. It is kept until the pipeline changes, see {@link #of}.</p>
 */
public final class StockPipeline {

    private final ChannelHandlerContext[] contexts; // from the socket to the packets, to notice a change
    private final ProtocolInfo<?> protocol;

    private ChannelHandlerContext prepender;
    private CompressionEncoder compressor;
    private ChannelHandlerContext compressorContext;
    private PacketEncoder<?> encoder;
    private ChannelHandlerContext encoderContext;
    private boolean known = true; // the server's handlers are there, in the server's order
    private boolean foreignWire; // somebody else sees finished frames
    private boolean foreignFrames; // somebody else sees the bytes of every packet
    private boolean foreignPackets; // somebody else sees the packets
    @Nullable
    private Pass pass; // past those who see the bytes of every packet, if they are known

    private StockPipeline(final Connection connection, final ChannelHandlerContext[] contexts) {
        this.contexts = contexts;
        this.protocol = connection.weft$playProtocol;
        PacketBundleUnpacker unpacker = null;
        for (final ChannelHandlerContext context : contexts) {
            final ChannelHandler handler = context.handler();
            final Class<?> type = handler.getClass();
            if (!Handlers.seesWrites(handler) || Handlers.isIgnored(context.name())) {
                continue;
            }
            if (this.prepender == null) {
                if (type == Varint21LengthFieldPrepender.class && ((Varint21LengthFieldPrepender) handler).weft$collector() != null) { // not one that a plugin has made
                    this.prepender = context;
                } else if (type != ReadTimeoutHandler.class && type != CipherEncoder.class) {
                    this.foreignWire = true;
                }
            } else if (this.encoder == null) {
                if (type == PacketEncoder.class) {
                    this.encoder = (PacketEncoder<?>) handler;
                    this.encoderContext = context;
                } else if (type == CompressionEncoder.class && this.compressor == null && !this.foreignFrames) {
                    this.compressor = (CompressionEncoder) handler;
                    this.compressorContext = context;
                } else {
                    this.foreignFrames = true;
                }
            } else if (type == PacketBundleUnpacker.class && unpacker == null) {
                unpacker = (PacketBundleUnpacker) handler;
            } else if (!isHackfix(type) && !weft.compat.protocollib.ProtocolLib.isWireEncoder(type)) { // Weft - heavy
                this.foreignPackets = true;
            }
        }
        // The server's own classes may have been given a codec that is not the server's.
        if (this.encoder == null || this.encoder.weft$protocolInfo() != this.protocol || this.protocol.id() != ConnectionProtocol.PLAY
            || unpacker != null && unpacker.weft$bundlerInfo() != this.protocol.bundlerInfo()) {
            this.known = false;
        }
        if (this.encoder != null) {
            this.pass = this.foreignFrames ? Pass.between(this.encoderContext, this.prepender) : null;
            this.encoder.weft$pass = this.pass;
            this.encoder.weft$isUsual = this.known;
            this.encoder.weft$isWatched = this.foreignPackets || this.foreignFrames;
            if (this.encoder.weft$isWatched || this.foreignWire) {
                NetLoops.seen(); // many plugins come when a player has joined, and not before
            }
        }
    }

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

    private static final ClassValue<Boolean> NETTY = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            return type.getClassLoader() == Channel.class.getClassLoader() && type.getName().startsWith("io.netty.channel.");
        }
    };

    private static boolean isNetty(final Class<?> type) {
        return NETTY.get(type);
    }

    /**
     * On the event loop of the channel.
     *
     * @param channel of the connection
     * @return null if the connection is not in the play phase or its pipeline is not one that the server has built
     */
    @Nullable
    public static StockPipeline of(final Connection connection, final Channel channel) {
        if (!isNetty(channel.getClass()) || !isNetty(channel.eventLoop().getClass()) || !Handlers.areKnown()) {
            return null; // replaced since the packet was sent
        }
        StockPipeline pipeline = connection.weft$pipeline;
        if (pipeline == null || !pipeline.isCurrent(connection, channel)) {
            final List<ChannelHandlerContext> contexts = new ArrayList<>(16);
            for (ChannelHandlerContext context = channel.pipeline().firstContext(); context != null; context = Handlers.next(context)) {
                contexts.add(context);
            }
            connection.weft$pipeline = pipeline = new StockPipeline(connection, contexts.toArray(new ChannelHandlerContext[0]));
        }
        return pipeline.known && !pipeline.encoder.weft$reportsPackets() && !JvmProfiler.INSTANCE.isRunning() ? pipeline : null;
    }

    private boolean isCurrent(final Connection connection, final Channel channel) {
        if (connection.weft$playProtocol != this.protocol) {
            return false;
        }
        final ChannelHandlerContext[] contexts = this.contexts;
        final int count = contexts.length;
        if (channel.pipeline().firstContext() != (count == 0 ? null : contexts[0])) {
            return false;
        }
        for (int i = 0; i < count; ++i) { // each is asked for the next one without waiting for the answer of the one before: for most players they come from the main memory
            if (Handlers.next(contexts[i]) != (i + 1 < count ? contexts[i + 1] : null)) {
                return false;
            }
        }
        return true;
    }

    /**
     * On the event loop of the channel.
     *
     * @return null unless the connection is in the play phase and all handlers that see outgoing data are the server's
     *     own, in the order in which the server adds them
     */
    @Nullable
    public static StockPipeline inspect(final Connection connection, final Channel channel) {
        final StockPipeline pipeline = of(connection, channel);
        return pipeline != null && pipeline.takesFrames() ? pipeline : null;
    }

    /** The handler that does nothing in {@link Connection#configurePacketHandler}. */
    private static boolean isHackfix(final Class<?> type) {
        return type.getSuperclass() == ChannelOutboundHandlerAdapter.class && type.getNestHost() == Connection.class;
    }

    /** Whether nobody but the server would see what is written here. */
    public boolean takesFrames() {
        return !this.foreignPackets && !this.foreignFrames && !this.foreignWire;
    }

    /** Whether nobody but the server sees the packets, so that they can be written as bytes behind the encoder. */
    public boolean takesBodies() {
        return !this.foreignPackets;
    }

    /** The way past plugins that see the bytes of every packet, null if there is none. */
    @Nullable
    Pass pass() {
        return this.pass;
    }

    public PacketEncoder<?> encoder() {
        return this.encoder;
    }

    public ChannelHandlerContext encoderContext() {
        return this.encoderContext;
    }

    /** Adds the length. Everything written from here on is encrypted and flushed as usual, but see {@link #collector}. */
    public ChannelHandlerContext prepender() {
        return this.prepender;
    }

    /** Has to be asked first by everyone who writes at {@link #prepender}, because it may hold back earlier packets. */
    public WriteCollector collector() {
        return ((Varint21LengthFieldPrepender) this.prepender.handler()).weft$collector();
    }

    /** Null if packets are not compressed. */
    @Nullable
    public CompressionEncoder compressor() {
        return this.compressor;
    }

    @Nullable
    public ChannelHandlerContext compressorContext() {
        return this.compressorContext;
    }

    /** Packets of at least this many bytes are compressed, -1: none. */
    public int threshold() {
        return this.compressor == null ? -1 : this.compressor.getThreshold();
    }
}
