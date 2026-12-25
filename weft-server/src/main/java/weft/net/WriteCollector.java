package weft.net;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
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
    @Nullable
    private Receipt receipt; // of those among them that have a promise
    private int usualCount;
    private int usualSize = 512;
    @Nullable
    TapeConnection waiting; // has something for this player that was sent before
    @Nullable
    TapeConnection tape; // of this player, if he has one
    @Nullable
    private ByteBuf spare; // to encode a packet into
    // for a handler of a plugin next to the socket
    @Nullable
    private Wire wire;
    private boolean hasNoWire; // looked for one
    @Nullable
    private LoopBytes loopBytes;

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

    /** Before the connection is closed, whoever does it: what Paper would have flushed by now has to go out. */
    public void beforeClose(final ChannelHandlerContext prepender) {
        this.handOver(prepender);
        if (this.tape != null && this.tape.owesFlush()) {
            this.tape.flush();
        }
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

    /** Whether {@link #begin} would refuse and do nothing else, until the next flush: somebody next to the socket wants every packet on its own. */
    public boolean isRefused() {
        return this.refused && this.collected == null && this.waiting == null;
    }

    /** Whether everybody between here and the socket takes the packets as one stream of bytes. */
    private static boolean isOurs(final ChannelHandlerContext prepender) {
        return Handlers.areKnown() && stranger(prepender) == null;
    }

    /** The first one between here and the socket who has to be given every packet on its own. */
    @Nullable
    private static ChannelHandlerContext stranger(final ChannelHandlerContext prepender) {
        ChannelHandlerContext context = Handlers.previous(prepender);
        for (ChannelHandlerContext next; (next = Handlers.previous(context)) != null; context = next) {
            final ChannelHandler handler = context.handler();
            if (Handlers.seesWrites(handler) && handler.getClass() != ReadTimeoutHandler.class && handler.getClass() != CipherEncoder.class
                && !STREAM_HANDLERS.contains(context.name()) && !Handlers.isIgnored(context.name())) {
                return context;
            }
        }
        return null;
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

    /**
     * What the prepender gets while somebody next to the socket wants every packet on its own, after {@link #write(ChannelHandlerContext, ByteBuf, ChannelPromise)} has refused it. He gets
     * a buffer for every packet as in Paper, but one that costs nearly nothing, and what he hands on is put together behind him, see {@link Wire}.
     */
    public boolean writeSeen(final ChannelHandlerContext prepender, final ByteBuf packet, final ChannelPromise promise) {
        final int length = packet.readableBytes();
        if (!this.play || length >= LARGE || !LoopBytes.SWITCH.on() || !this.findWire(prepender)) {
            return false;
        }
        final LoopBytes loop = this.loopBytes = LoopBytes.here(this.loopBytes);
        final int header = VarInt.getByteSize(length);
        final LentBuf frame;
        if (packet instanceof final LentBuf lent && lent.isWhole() && lent.roomOfItsOnlyOwner() >= header) {
            final int from = lent.from() - header;
            QuickBytes.varInt(lent.source(), from, length);
            frame = loop.show(prepender.alloc(), lent.source(), from, lent.from() + length, 0);
        } else {
            frame = loop.show(prepender.alloc(), packet, header, length);
            QuickBytes.varInt(frame.source(), frame.from(), length);
        }
        packet.release();
        prepender.write(frame, promise);
        return true;
    }

    private boolean findWire(final ChannelHandlerContext prepender) {
        if (this.wire == null) {
            if (this.hasNoWire) {
                return false;
            }
            this.wire = Wire.of(prepender);
            if (this.wire == null) {
                this.hasNoWire = true;
                final ChannelHandlerContext stranger = Handlers.areKnown() ? stranger(prepender) : null;
                if (stranger != null) {
                    Handlers.reportWire(stranger);
                }
                return false;
            }
        }
        this.wire.setCollects(true);
        return true;
    }

    /**
     * What the compressor gets if a handler that is not the server's comes behind it or behind the prepender.
     *
     * @return false if the compressor has to do it, the packet is still its own then
     */
    public static boolean lendCompressed(final ChannelHandlerContext context, final CompressionEncoder compressor, final ByteBuf packet, final ChannelPromise promise) {
        if (!compressor.weft$isOfServer() || !LoopBytes.SWITCH.on()) {
            return false;
        }
        final int length = packet.readableBytes();
        final LoopBytes loop = LoopBytes.here(compressor.weft$bytes);
        compressor.weft$bytes = loop;
        final LentBuf result;
        if (length < compressor.getThreshold()) {
            if (length >= LARGE) {
                return false;
            }
            if (packet instanceof final LentBuf lent && lent.isWhole() && lent.roomOfItsOnlyOwner() > 0) {
                lent.source()[lent.from() - 1] = 0;
                result = loop.show(context.alloc(), lent.source(), lent.from() - 1, lent.from() + length, lent.room() - 1);
            } else {
                result = loop.show(context.alloc(), packet, 1, length);
            }
        } else {
            final byte[] packed;
            try {
                packed = Packed.of(context, compressor, packet);
            } catch (final Throwable e) { // as Netty does it if the compressor fails
                packet.release();
                throw e instanceof final EncoderException known ? known : new EncoderException(e);
            }
            if (packed == null) {
                return false;
            }
            result = loop.show(context.alloc(), packed, 0, packed.length, 0);
        }
        packet.release();
        context.write(result, promise);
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
            collector.write(next, packet, compressor, context, promise, true);
        } catch (final EncoderException e) {
            throw e;
        } catch (final Throwable e) {
            throw new EncoderException(e);
        } finally {
            packet.release();
        }
        return true;
    }

    /**
     * What the encoder made of a packet, if only the compressor is between it and the prepender.
     *
     * @param often whether others are likely to get the same bytes and have to come this way too, because somebody looks at the packets
     */
    public void write(final ChannelHandlerContext prepender, final ByteBuf packet, @Nullable final CompressionEncoder compressor, @Nullable final ChannelHandlerContext compressorContext, final ChannelPromise promise, final boolean often) throws Exception {
        if (often && compressor != null && packet.readableBytes() >= compressor.getThreshold()) {
            final byte[] packed = Packed.of(compressorContext, compressor, packet);
            if (packed != null) {
                if (packed.length >= LARGE) {
                    this.handOver(prepender);
                    ((Varint21LengthFieldPrepender) prepender.handler()).weft$writeAlone(prepender, Unpooled.wrappedBuffer(packed), promise);
                } else if (isWanted(promise)) {
                    final ByteBuf out = this.room(prepender, packed.length, promise);
                    VarInt.write(out, packed.length);
                    out.writeBytes(packed);
                }
                return;
            }
        }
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
            if (this.receipt == null) {
                this.receipt = new Receipt(this.usualCount);
            }
            this.receipt.add(promise);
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
        final boolean ours = isOurs(prepender);
        if (this.wire != null) {
            this.wire.setCollects(!ours); // or it is one piece already
        }
        final ChannelFuture written = ours ? prepender.write(collected) : writeOneByOne(prepender, collected);
        final Receipt receipt = this.receipt;
        if (receipt == null) {
            written.addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE);
            return;
        }
        this.receipt = null;
        this.usualCount = receipt.count();
        written.addListener(receipt);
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
