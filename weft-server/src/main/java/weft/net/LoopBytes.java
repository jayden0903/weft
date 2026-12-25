package weft.net;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.Unpooled;
import io.netty.buffer.UnpooledHeapByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.util.concurrent.FastThreadLocal;
import javax.annotation.Nullable;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * Where one network thread puts the bytes of the packets that a handler of a plugin is going to see, one behind the other in an array that is never used twice. So a {@link LentBuf} can show a
 * part of it for as long as somebody has it. In front of every packet there is room for what the server adds to it later: its length, and that it is not compressed.
 */
public final class LoopBytes {

    /** Off: every handler gets a buffer from the pool, as in Paper. */
    public static final Switch SWITCH = Switch.of("lentbytes", true);

    static final int ROOM = 4; // three for the length, one for the compressor
    /** Larger packets are rare, and to copy them once more is not worth it. */
    static final int MOST = 2048;
    private static final int SHEET = 32 * 1024;
    private static final int KEPT = 64 * 1024; // a longer one was for a rare packet and goes

    private static final FastThreadLocal<LoopBytes> HERE = new FastThreadLocal<>() {
        @Override
        protected LoopBytes initialValue() {
            return new LoopBytes(Thread.currentThread());
        }
    };

    private final Thread thread;
    private byte[] sheet = new byte[SHEET];
    private int end;
    // two, because the next handler gets his before the last one is given back
    @Nullable
    private LentBuf spare;
    @Nullable
    private LentBuf otherSpare;
    @Nullable
    private ByteBuf scratch; // for a codec to write into

    LoopBytes(final Thread thread) {
        this.thread = thread;
    }

    /** The one of this thread. */
    static LoopBytes here() {
        return HERE.get();
    }

    /** The same, faster, if somebody has kept the last answer. */
    public static LoopBytes here(@Nullable final LoopBytes last) {
        return last != null && last.isHere() ? last : HERE.get();
    }

    boolean isHere() {
        return this.thread == Thread.currentThread();
    }

    /**
     * What the encoder hands on if a handler that is not the server's comes next.
     *
     * @param known whether the encoder belongs to the play phase as the server has built it
     */
    public <T extends PacketListener> ByteBuf encode(final ChannelHandlerContext context, final PacketEncoder<T> encoder, final Packet<T> packet, final boolean known) throws Exception {
        final ByteBufAllocator alloc = context.alloc();
        if (known && QuickBytes.isOn()) {
            final int from = this.begin(QuickBytes.MOST);
            int to;
            try {
                to = packet.weft$put(this.sheet, from);
            } catch (final RuntimeException e) {
                to = -1; // the codec will say what is wrong with it
            }
            if (to >= 0) {
                if (Weft.VERIFY) {
                    verify(encoder, packet, this.sheet, from, to);
                }
                return this.show(alloc, from, to);
            }
        }
        ByteBuf buffer = this.scratch;
        this.scratch = null; // an encoder that encodes another packet gets its own
        if (buffer == null) {
            buffer = new UnpooledHeapByteBuf(alloc, 256, Integer.MAX_VALUE);
        }
        try {
            encoder.weft$encodeFor(context, packet, buffer.clear());
            return buffer.readableBytes() <= MOST ? this.show(alloc, buffer) : alloc.ioBuffer(buffer.readableBytes()).writeBytes(buffer);
        } finally {
            if (buffer.capacity() <= KEPT) {
                this.scratch = buffer;
            }
        }
    }

    private static void verify(final PacketEncoder<?> encoder, final Packet<?> packet, final byte[] bytes, final int from, final int to) {
        final ByteBuf expected = Unpooled.buffer();
        encoder.weft$encode(packet, expected);
        Verify.check("quickbytes", expected.equals(Unpooled.wrappedBuffer(bytes, from, to - from)), () -> packet.type().toString());
    }

    /** Where the next packet begins in {@link #sheet}. It may have so many bytes, and it is not there before {@link #show}. */
    int begin(final int bytes) {
        if (this.end + ROOM + bytes > SHEET) {
            this.sheet = new byte[SHEET];
            this.end = 0;
        }
        return this.end + ROOM;
    }

    byte[] sheet() {
        return this.sheet;
    }

    /** After {@link #begin}: the packet is written up to here. */
    LentBuf show(final ByteBufAllocator alloc, final int from, final int to) {
        this.end = to;
        return this.take().show(alloc, this.sheet, from, to - from, ROOM);
    }

    /** A copy of these bytes with room in front of them. */
    LentBuf show(final ByteBufAllocator alloc, final ByteBuf bytes) {
        final int length = bytes.readableBytes();
        final int from = this.begin(length);
        LentBuf.copy(bytes, this.sheet, from);
        return this.show(alloc, from, from + length);
    }

    /** The same behind so many zeros, which are part of what is shown. The room is in front of that. */
    LentBuf show(final ByteBufAllocator alloc, final ByteBuf bytes, final int zeros, final int length) {
        final int at = this.begin(zeros + length);
        final byte[] sheet = this.sheet;
        for (int i = 0; i < zeros; ++i) {
            sheet[at + i] = 0;
        }
        LentBuf.copy(bytes, sheet, at + zeros);
        return this.show(alloc, at, at + zeros + length);
    }

    /** A part of any array that does not change any more. */
    LentBuf show(final ByteBufAllocator alloc, final byte[] source, final int from, final int to, final int room) {
        return this.take().show(alloc, source, from, to - from, room);
    }

    private LentBuf take() {
        LentBuf spare = this.spare;
        if (spare != null) {
            this.spare = null;
            return spare;
        }
        spare = this.otherSpare;
        if (spare != null) {
            this.otherSpare = null;
            return spare;
        }
        return new LentBuf(this);
    }

    /** One that is as good as new: nobody has it any more. */
    void back(final LentBuf buffer) {
        if (this.spare == null) {
            this.spare = buffer;
        } else {
            this.otherSpare = buffer;
        }
    }
}
