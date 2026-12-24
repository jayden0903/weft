package weft.net;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.EncoderException;
import io.netty.handler.timeout.ReadTimeoutHandler;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.network.CipherEncoder;
import net.minecraft.network.CompressionEncoder;
import net.minecraft.network.VarInt;
import net.minecraft.network.Varint21LengthFieldPrepender;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * Collects finished packets of one connection in one buffer until they are flushed. Every packet still goes through all
 * handlers on its own, only the last step is shared: the socket gets one piece of memory instead of one for each packet,
 * which is most of what sending small packets costs.
 *
 * <p>Belongs to the {@link net.minecraft.network.Varint21LengthFieldPrepender} that the server creates, on the event loop
 * only, and only in the play phase: before that, encryption and compression are switched on between two packets.</p>
 */
public final class WriteCollector {

    public static final Switch SWITCH = Switch.of("collector", true);

    /** Names of handlers next to the socket that do not mind to see several packets in one buffer. */
    private static final Set<String> STREAM_HANDLERS = Set.copyOf(List.of(System.getProperty("weft.net.streamHandlers", "").split(",")));

    private static final int LARGE = 8 * 1024; // a packet of this size gets a buffer of its own
    private static final int FULL = 32 * 1024;

    private boolean play;
    private boolean watched;
    private boolean refused; // somebody next to the socket wants every packet on its own; asked again after the next flush
    @Nullable
    private ByteBuf collected;
    private int packets;
    private long handedOver; // packets, until now
    private final List<ChannelPromise> promises = new ArrayList<>(); // of those among them that somebody waits for
    private int usualSize = 512;
    @Nullable
    TapeConnection waiting; // has something for this player that was sent before
    @Nullable
    private ByteBuf spare; // to encode a packet into

    static boolean isSmall(final int bytes) {
        return bytes < LARGE;
    }

    /** Which phase the connection is in from now on. */
    public void setPlay(final ChannelHandlerContext prepender, final boolean play) {
        this.flush(prepender);
        this.play = play && prepender.channel().isOpen();
        if (!play) {
            NetLoops.look(prepender.pipeline());
        }
        if (play && !this.watched) {
            this.watched = true;
            // When the client hangs up nobody calls close(), and the server's handler has to be there when these packets fail.
            prepender.channel().closeFuture().addListener(future -> this.close(prepender));
        }
    }

    /** Whether packets are collected right now. Otherwise the caller writes them as before, everything earlier is on its way. */
    public boolean begin(final ChannelHandlerContext prepender) {
        if (this.waiting != null) {
            this.waiting.writeNow();
        }
        if (this.collected != null) {
            if (SWITCH.on()) {
                return true;
            }
            this.handOver(prepender);
            return false;
        }
        if (!this.play || this.refused || !SWITCH.on()) {
            return false;
        }
        if (prepender.channel().isOpen() && isOurs(prepender)) {
            return true;
        }
        this.refused = true;
        return false;
    }

    /** Before a flush. */
    public void flush(final ChannelHandlerContext prepender) {
        this.refused = false;
        this.handOver(prepender);
    }

    /** The next handler that a packet would come to, null if it is unknown. */
    @Nullable
    public static ChannelHandlerContext towardsSocket(final ChannelHandlerContext context) {
        if (!Handlers.areKnown()) {
            return null;
        }
        ChannelHandlerContext next = Handlers.previous(context);
        while (next != null && !Handlers.seesWrites(next.handler())) {
            next = Handlers.previous(next);
        }
        return next;
    }

    /** Whether everybody between here and the socket takes the packets as one stream of bytes. */
    private static boolean isOurs(final ChannelHandlerContext prepender) {
        if (!Handlers.areKnown()) {
            return false;
        }
        ChannelHandlerContext context = Handlers.previous(prepender);
        for (ChannelHandlerContext next; (next = Handlers.previous(context)) != null; context = next) {
            final ChannelHandler handler = context.handler();
            if (Handlers.seesWrites(handler) && handler.getClass() != ReadTimeoutHandler.class && handler.getClass() != CipherEncoder.class
                && !STREAM_HANDLERS.contains(context.name()) && !Handlers.isIgnored(context.name())) {
                Handlers.reportWire(context);
                return false;
            }
        }
        return true;
    }

    /** What the prepender gets. */
    public boolean write(final ChannelHandlerContext prepender, final ByteBuf packet, final ChannelPromise promise) {
        if (!this.begin(prepender)) {
            return false;
        }
        if (packet.readableBytes() >= LARGE) {
            this.handOver(prepender);
            return false;
        }
        try {
            if (isWanted(promise)) {
                this.append(prepender, packet, promise);
            }
        } finally {
            packet.release();
        }
        return true;
    }

    private static final Switch COMPRESSED = Switch.of("collector.compressed", true);

    /**
     * What the compressor gets from a handler that is not the server's, without a buffer of its own for every packet.
     *
     * @return false if the compressor has to do it, the packet is still its own then
     */
    public static boolean writeCompressed(final ChannelHandlerContext context, final CompressionEncoder compressor, final ByteBuf packet, final ChannelPromise promise) {
        if (!COMPRESSED.on()) {
            return false;
        }
        final ChannelHandlerContext next = towardsSocket(context);
        if (next == null || next.handler().getClass() != Varint21LengthFieldPrepender.class
            || !(((Varint21LengthFieldPrepender) next.handler()).weft$collector() instanceof final WriteCollector collector) || !collector.begin(next)) {
            return false;
        }
        try {
            collector.write(next, packet, compressor, context, promise);
        } catch (final EncoderException e) {
            throw e;
        } catch (final Throwable e) {
            throw new EncoderException(e);
        } finally {
            packet.release();
        }
        return true;
    }

    /** What the encoder made of a packet, if only the compressor is between it and the prepender. */
    public void write(final ChannelHandlerContext prepender, final ByteBuf packet, @Nullable final CompressionEncoder compressor, @Nullable final ChannelHandlerContext compressorContext, final ChannelPromise promise) throws Exception {
        if (compressor != null && packet.readableBytes() >= compressor.getThreshold() || packet.readableBytes() >= LARGE) {
            final ByteBuf body = compressor == null ? packet.retain() : compressor.weft$encode(compressorContext, packet);
            if (body.readableBytes() >= LARGE) {
                this.handOver(prepender);
                ((Varint21LengthFieldPrepender) prepender.handler()).weft$writeAlone(prepender, body, promise);
                return;
            }
            try {
                if (isWanted(promise)) {
                    this.append(prepender, body, promise);
                }
            } finally {
                body.release();
            }
            return;
        }
        if (isWanted(promise)) {
            final int length = packet.readableBytes() + (compressor == null ? 0 : 1);
            final ByteBuf out = this.room(prepender, length, promise);
            VarInt.write(out, length);
            if (compressor != null) {
                out.writeByte(0);
            }
            out.writeBytes(packet, packet.readerIndex(), packet.readableBytes());
        }
    }

    /** How many packets came here so far. */
    long collected() {
        return this.handedOver + this.packets;
    }

    /** Packets with their lengths. */
    void writeFrames(final ChannelHandlerContext prepender, final byte[] frames, final int from, final int to, final int count) {
        if (!this.play) {
            return; // closed a moment ago
        }
        final ByteBuf out = this.room(prepender, to - from, null);
        out.writeBytes(frames, from, to - from);
        this.packets += count - 1;
    }

    /** One packet as the encoder makes it, too small to be compressed. */
    void writeBody(final ChannelHandlerContext prepender, final byte[] body, final int threshold) {
        if (!this.play) {
            return;
        }
        final int length = body.length + (threshold < 0 ? 0 : 1);
        final ByteBuf out = this.room(prepender, length, null);
        VarInt.write(out, length);
        if (threshold >= 0) {
            out.writeByte(0);
        }
        out.writeBytes(body);
    }

    private void append(final ChannelHandlerContext prepender, final ByteBuf packet, final ChannelPromise promise) {
        final int length = packet.readableBytes();
        final ByteBuf out = this.room(prepender, length, promise);
        VarInt.write(out, length);
        out.writeBytes(packet, packet.readerIndex(), length);
    }

    /** Netty does not send a packet either if its promise was cancelled before. */
    private static boolean isWanted(final ChannelPromise promise) {
        return promise.isVoid() || promise.setUncancellable();
    }

    /** Where the next packet goes. */
    private ByteBuf room(final ChannelHandlerContext prepender, final int bytes, @Nullable final ChannelPromise promise) {
        if (this.collected != null && this.collected.readableBytes() + bytes > FULL) {
            this.handOver(prepender);
        }
        if (this.collected == null) {
            this.collected = prepender.alloc().directBuffer(Math.max(this.usualSize, bytes + 3));
        }
        if (promise != null && !promise.isVoid()) {
            this.promises.add(promise);
        }
        ++this.packets;
        return this.collected;
    }

    /** Writes everything collected so far. Whoever writes past this object has to call it first. */
    public void handOver(final ChannelHandlerContext prepender) {
        final ByteBuf collected = this.collected;
        if (collected == null) {
            return;
        }
        this.collected = null;
        if (Weft.VERIFY) {
            this.verify(collected);
        }
        this.handedOver += this.packets;
        this.packets = 0;
        this.usualSize = Math.max(256, Math.min(FULL, Math.max(collected.readableBytes() * 5 / 4, this.usualSize * 7 / 8)));
        final ChannelFuture written = isOurs(prepender) ? prepender.write(collected) : writeOneByOne(prepender, collected);
        if (this.promises.isEmpty()) {
            written.addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE);
            return;
        }
        final ChannelPromise[] promises = this.promises.toArray(new ChannelPromise[0]);
        this.promises.clear();
        written.addListener(future -> {
            final Throwable cause = future.isSuccess() ? null : future.cause();
            for (final ChannelPromise promise : promises) {
                if (cause == null) {
                    promise.trySuccess();
                } else {
                    promise.tryFailure(cause);
                }
            }
        });
    }

    /** Somebody has come between here and the socket since these packets were collected. */
    private static ChannelFuture writeOneByOne(final ChannelHandlerContext prepender, final ByteBuf collected) {
        try {
            while (true) {
                final int start = collected.readerIndex();
                collected.skipBytes(VarInt.read(collected));
                final int length = collected.readerIndex() - start;
                final ChannelFuture written = prepender.write(prepender.alloc().directBuffer(length).writeBytes(collected, start, length));
                if (!collected.isReadable()) {
                    return written;
                }
                written.addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE);
            }
        } finally {
            collected.release();
        }
    }

    /** The prepender leaves the pipeline. */
    public void close(final ChannelHandlerContext prepender) {
        // If another handler has taken its place, Netty lets both neighbours be that one, which would add the lengths a second time.
        final ChannelHandlerContext next = Handlers.areKnown() ? Handlers.next(prepender) : null;
        this.handOver(next != null && next == Handlers.previous(prepender) ? next : prepender);
        this.play = false;
        if (this.spare != null) {
            this.spare.release();
            this.spare = null;
        }
    }

    /** An empty buffer for one packet. */
    public ByteBuf takeSpare(final ChannelHandlerContext prepender) {
        final ByteBuf spare = this.spare;
        if (spare == null) {
            return prepender.alloc().directBuffer(256);
        }
        this.spare = null;
        return spare;
    }

    public void giveBack(final ByteBuf buffer) {
        if (this.spare != null || !this.play || buffer.capacity() > LARGE || buffer.refCnt() != 1) {
            buffer.release();
        } else {
            this.spare = buffer.clear();
        }
    }

    private void verify(final ByteBuf collected) {
        final ByteBuf copy = collected.duplicate();
        int found = 0;
        while (copy.isReadable()) {
            final int length = VarInt.read(copy);
            if (length > copy.readableBytes()) {
                found = -1;
                break;
            }
            copy.skipBytes(length);
            ++found;
        }
        final int packets = this.packets;
        final int result = found;
        Verify.check("collector.packets", result == packets, () -> packets + " packets collected, " + result + " found");
    }
}
