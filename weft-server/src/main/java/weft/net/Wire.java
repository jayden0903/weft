package weft.net;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.channel.ChannelPromise;
import io.netty.channel.EventLoop;
import io.netty.channel.RecvByteBufAllocator;
import java.lang.reflect.Field;
import java.net.SocketAddress;
import javax.annotation.Nullable;
import org.slf4j.LoggerFactory;
import weft.Switch;

/**
 * The very end of a pipeline, behind the last handler. If a handler of a plugin sits next to the socket, it has to be given every packet on its own. What comes out behind it is
 * put together here until the next flush, so that the socket gets one piece of memory for many packets. For the handlers nothing is different: each of them sees every packet, can change it, keep it,
 * drop it or write others, and here everything arrives in the order in which they have written it.
 *
 * <p>Without such a handler {@link WriteCollector} does the same earlier, and this object is not there or hands on what it gets. On the event loop only.</p>
 */
final class Wire implements Channel.Unsafe {

    static final Switch SWITCH = Switch.of("wire", true);

    private static final int LARGE = 8 * 1024; // what is as long as that goes on its own
    private static final int FULL = 32 * 1024;

    private final Channel channel;
    private final Channel.Unsafe socket;
    private boolean collects;
    @Nullable
    private ByteBuf collected;
    private int usualSize = 512;
    @Nullable
    private Receipt receipt; // of what is collected
    private int usualCount;

    private Wire(final Channel channel, final Channel.Unsafe socket) {
        this.channel = channel;
        this.socket = socket;
    }

    /**
     * Puts one at the end of this pipeline, or finds the one that is there.
     *
     * @return null if this Netty is not the known one: then every packet goes to the socket on its own
     */
    @Nullable
    static Wire of(final ChannelHandlerContext somebody) {
        final Channel channel = somebody.channel();
        if (!SWITCH.on() || !Handlers.areKnown() || !StockPipeline.isStockChannel(channel) || !channel.isOpen()) {
            return null;
        }
        ChannelHandlerContext head = somebody;
        for (ChannelHandlerContext next = head; next != null; next = Handlers.previous(next)) {
            head = next;
        }
        try {
            final Field field = head.getClass().getDeclaredField("unsafe");
            field.setAccessible(true);
            final Channel.Unsafe there = (Channel.Unsafe) field.get(head);
            if (there instanceof final Wire wire) {
                return wire;
            }
            if (there != channel.unsafe()) { // somebody else had the same idea
                return null;
            }
            final Wire wire = new Wire(channel, there);
            field.set(head, wire);
            channel.closeFuture().addListener(future -> wire.handOver()); // nobody calls close() if the client hangs up
            return wire;
        } catch (final ReflectiveOperationException | RuntimeException e) {
            LoggerFactory.getLogger(Wire.class).warn("This Netty is not the one Weft knows, every packet goes to the socket on its own if a plugin looks at it there", e);
            return null;
        }
    }

    /** Whether single packets come from now on. */
    void setCollects(final boolean collects) {
        this.collects = collects;
    }

    @Override
    public void write(final Object message, final ChannelPromise promise) {
        if (this.collects && message instanceof final ByteBuf bytes) {
            final int length = bytes.readableBytes();
            if (length < LARGE && this.channel.isOpen()) {
                this.collect(bytes, length, promise);
                return;
            }
        }
        this.handOver();
        this.socket.write(message, promise);
    }

    private void collect(final ByteBuf bytes, final int length, final ChannelPromise promise) {
        try {
            if (!promise.isVoid() && !promise.setUncancellable()) {
                return; // Netty does not send it either then
            }
            if (this.collected != null && this.collected.readableBytes() + length > FULL) {
                this.handOver();
            }
            ByteBuf collected = this.collected;
            if (collected == null) {
                this.collected = collected = this.channel.alloc().directBuffer(Math.max(this.usualSize, length));
            }
            final int before = collected.writerIndex();
            try {
                if (bytes instanceof final LentBuf lent && lent.isWhole()) {
                    collected.writeBytes(lent.source(), lent.from(), length);
                } else {
                    collected.writeBytes(bytes, bytes.readerIndex(), length);
                }
            } catch (final RuntimeException e) {
                collected.writerIndex(before);
                promise.tryFailure(e);
                return;
            }
            if (!promise.isVoid()) {
                if (this.receipt == null) {
                    this.receipt = new Receipt(this.usualCount);
                }
                this.receipt.add(promise);
            }
        } finally {
            bytes.release();
        }
    }

    /** Everything collected so far goes to the socket, before anything else does. */
    private void handOver() {
        final ByteBuf collected = this.collected;
        if (collected == null) {
            return;
        }
        final Receipt receipt = this.receipt;
        this.collected = null;
        this.receipt = null;
        this.usualSize = Math.max(256, Math.min(FULL, Math.max(collected.readableBytes() * 5 / 4, this.usualSize * 7 / 8)));
        final ChannelPromise written = this.channel.newPromise();
        if (receipt == null) {
            written.addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE);
        } else {
            this.usualCount = receipt.count();
            written.addListener(receipt);
        }
        this.socket.write(collected, written);
    }

    @Override
    public void flush() {
        this.handOver();
        this.socket.flush();
    }

    @Override
    public void close(final ChannelPromise promise) {
        this.handOver();
        this.socket.close(promise);
    }

    @Override
    public void disconnect(final ChannelPromise promise) {
        this.handOver();
        this.socket.disconnect(promise);
    }

    @Override
    public void deregister(final ChannelPromise promise) {
        this.handOver();
        this.socket.deregister(promise);
    }

    @Override
    public void closeForcibly() {
        this.handOver();
        this.socket.closeForcibly();
    }

    // ---- as it is

    @Override
    public RecvByteBufAllocator.Handle recvBufAllocHandle() {
        return this.socket.recvBufAllocHandle();
    }

    @Override
    public SocketAddress localAddress() {
        return this.socket.localAddress();
    }

    @Override
    public SocketAddress remoteAddress() {
        return this.socket.remoteAddress();
    }

    @Override
    public void register(final EventLoop loop, final ChannelPromise promise) {
        this.socket.register(loop, promise);
    }

    @Override
    public void bind(final SocketAddress address, final ChannelPromise promise) {
        this.socket.bind(address, promise);
    }

    @Override
    public void connect(final SocketAddress remote, final SocketAddress local, final ChannelPromise promise) {
        this.socket.connect(remote, local, promise);
    }

    @Override
    public void beginRead() {
        this.socket.beginRead();
    }

    @Override
    public ChannelPromise voidPromise() {
        return this.socket.voidPromise();
    }

    @Override
    public ChannelOutboundBuffer outboundBuffer() {
        return this.socket.outboundBuffer();
    }
}
