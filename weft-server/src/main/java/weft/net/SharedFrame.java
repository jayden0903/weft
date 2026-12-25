package weft.net;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import java.util.Arrays;
import java.util.Locale;
import javax.annotation.Nullable;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.Packet;
import weft.Verify;

/**
 * The bytes of one packet as they go to the socket (before encryption), for all players who get the same packet. The
 * event loop that needs them first encodes and compresses them; if two do so at once, both get the same result.
 */
public final class SharedFrame {

    /** What fits into the three bytes of the length. Larger packets take the normal path, which knows how to fail. */
    private static final int MAX_BYTES = (1 << 21) - 1;
    private static final byte[] TOO_LARGE = new byte[0];

    private final Packet<?> packet;
    private final boolean text;
    @Nullable
    private final Locale locale; // if there is text
    private volatile Encoded encoded;

    private record Encoded(int threshold, byte[] bytes) {
    }

    /** @param packet no plugin may have seen it, and nothing in it may change any more */
    SharedFrame(final Packet<?> packet) {
        this(packet, false, null);
    }

    /** @param text whether it is for players with this language only */
    SharedFrame(final Packet<?> packet, final boolean text, @Nullable final Locale locale) {
        this.packet = packet;
        this.text = text;
        this.locale = locale;
    }

    /** How many bytes it keeps. */
    int size() {
        final Encoded encoded = this.encoded;
        return encoded == null ? 0 : encoded.bytes.length;
    }

    /** On the event loop. Null if the packet has to take the normal path. */
    @Nullable
    private byte[] bytes(final Channel channel, final StockPipeline pipeline) throws Exception {
        final int threshold = pipeline.threshold();
        Encoded encoded = this.encoded;
        if (encoded == null || encoded.threshold != threshold) {
            encoded = this.encoded = new Encoded(threshold, this.encode(channel, pipeline, threshold, this.packet));
        }
        return encoded.bytes == TOO_LARGE ? null : encoded.bytes;
    }

    /** On the event loop. False if the packet has to take the normal path. */
    boolean send(final Channel channel, final StockPipeline pipeline) throws Exception {
        final byte[] bytes = this.bytes(channel, pipeline);
        if (bytes == null) {
            return false;
        }
        if (WriteCollector.isSmall(bytes.length) && pipeline.collector().begin(pipeline.prepender())) {
            pipeline.collector().writeFrames(pipeline.prepender(), bytes, 0, bytes.length, 1);
        } else {
            this.write(channel, pipeline).addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE);
        }
        return true;
    }

    /** On the event loop. Null if the packet has to take the normal path. */
    @Nullable
    ChannelFuture write(final Channel channel, final StockPipeline pipeline) throws Exception {
        final byte[] bytes = this.bytes(channel, pipeline);
        if (bytes == null) {
            return null;
        }
        pipeline.collector().handOver(pipeline.prepender());
        // Encryption works in place, so every connection needs its own buffer.
        return pipeline.prepender().write(channel.alloc().directBuffer(bytes.length).writeBytes(bytes));
    }

    /** What the encoder, the compressor and the prepender would make of the packet. */
    private byte[] encode(final Channel channel, final StockPipeline pipeline, final int threshold, final Packet<?> packet) throws Exception {
        final ByteBuf body = channel.alloc().directBuffer();
        ByteBuf payload = body;
        try {
            if (this.text) {
                pipeline.encoder().weft$encode(packet, body, this.locale);
            } else {
                pipeline.encoder().weft$encode(packet, body);
            }
            if (body.readableBytes() > MAX_BYTES) {
                return TOO_LARGE;
            }
            if (threshold >= 0) {
                payload = pipeline.compressor().weft$encode(pipeline.compressorContext(), body);
            }
            final int length = payload.readableBytes();
            if (length > MAX_BYTES) {
                return TOO_LARGE;
            }
            final byte[] frame = new byte[VarInt.getByteSize(length) + length];
            VarInt.write(Unpooled.wrappedBuffer(frame).writerIndex(0), length);
            payload.getBytes(payload.readerIndex(), frame, frame.length - length, length);
            return frame;
        } finally {
            if (payload != body) {
                payload.release();
            }
            body.release();
        }
    }

    /** What the shared bytes are made of. */
    Packet<?> packet() {
        return this.packet;
    }

    /** Verify mode: whether another packet for this frame would have become the same bytes. */
    void verify(final String check, final Channel channel, final StockPipeline pipeline, final Packet<?> packet) throws Exception {
        final Encoded encoded = this.encoded;
        if (encoded != null) {
            final byte[] own = this.encode(channel, pipeline, encoded.threshold, packet);
            Verify.check(check, Arrays.equals(own, encoded.bytes), () -> packet.type() + " has " + own.length + " bytes, shared " + encoded.bytes.length);
        }
    }
}
