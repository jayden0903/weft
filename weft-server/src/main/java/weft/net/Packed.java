package weft.net;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.ChannelHandlerContext;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import javax.annotation.Nullable;
import net.minecraft.network.CompressionEncoder;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * What the compressor made of the last large packets. If a plugin looks at every packet, each player's own pipeline encodes and compresses it, although chunks and light are the same for all who see them.
 * Here the bytes themselves are compared, all of them, after every handler has had them: whatever one of them has changed counts, and whoever has not changed anything
 * gets what the compressor has made for somebody else. It makes the same of the same bytes every time.
 */
public final class Packed {

    private static final Switch SWITCH = Switch.of("packed", true);
    private static final int SETS = 4096; // of two: a town full of players sees some thousand chunks
    private static final int LARGEST = 256 * 1024;
    /** Both the bytes and what became of them, for all together: at most 1.6 percent of the heap, and only if there are that many different packets. */
    private static final long MOST = Math.clamp(Runtime.getRuntime().maxMemory() >> 6, 4L << 20, 128L << 20);

    private static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.nativeOrder());

    private static final AtomicReferenceArray<Packed> KEPT = new AtomicReferenceArray<>(SETS * 2);
    private static final AtomicLong BYTES = new AtomicLong();
    private static int hand; // under the lock

    private final long hash;
    private final int level;
    private final byte[] plain;
    private final byte[] packed;
    private boolean used; // since the last time that there was no room; it does not matter if a thread sees this late

    private Packed(final long hash, final int level, final byte[] plain, final byte[] packed) {
        this.hash = hash;
        this.level = level;
        this.plain = plain;
        this.packed = packed;
    }

    /**
     * On the event loop.
     *
     * @param packet stays the caller's and is not changed
     * @return what the compressor makes of it, not to be written into. Null if the caller has to ask the compressor
     */
    @Nullable
    static byte[] of(final ChannelHandlerContext context, final CompressionEncoder compressor, final ByteBuf packet) throws Exception {
        final int length = packet.readableBytes();
        if (!SWITCH.on() || !compressor.weft$isOfServer() || length > LARGEST) {
            return null;
        }
        final byte[] plain;
        final int from;
        final boolean own;
        if (packet instanceof final LentBuf lent && lent.isWhole()) {
            plain = lent.source();
            from = lent.from();
            own = false;
        } else {
            plain = ByteBufUtil.getBytes(packet, packet.readerIndex(), length, true);
            from = 0;
            own = true;
        }
        final int level = compressor.weft$level();
        final long hash = hash(plain, from, length);
        final int set = ((int) (hash >>> 40) & SETS - 1) << 1;
        for (int i = set; i < set + 2; ++i) {
            final Packed known = KEPT.get(i);
            if (known != null && known.hash == hash && known.level == level && Arrays.equals(known.plain, 0, known.plain.length, plain, from, from + length)) {
                known.used = true;
                if (Weft.VERIFY) {
                    Verify.check("packed", Arrays.equals(compress(context, compressor, packet), known.packed), () -> length + " bytes are compressed in another way now");
                }
                return known.packed;
            }
        }
        final byte[] packed = compress(context, compressor, packet);
        keep(set, new Packed(hash, level, own ? plain : Arrays.copyOfRange(plain, from, from + length), packed));
        return packed;
    }

    private static byte[] compress(final ChannelHandlerContext context, final CompressionEncoder compressor, final ByteBuf packet) throws Exception {
        final ByteBuf packed = compressor.weft$encode(context, packet.duplicate()); // Java's own compressor moves the reader
        try {
            return ByteBufUtil.getBytes(packed);
        } finally {
            packed.release();
        }
    }

    private int bytes() {
        return this.plain.length + this.packed.length + 96;
    }

    private static void keep(final int set, final Packed packed) {
        final Packed first = KEPT.get(set);
        // The one that nobody has asked for goes first, of two such the older one, which is always the second.
        final boolean second = first != null && (first.used || KEPT.get(set + 1) == null || !KEPT.get(set + 1).used);
        replace(set + (second ? 1 : 0), packed);
        if (BYTES.addAndGet(packed.bytes()) > MOST) {
            makeRoom();
        }
    }

    private static void replace(final int index, @Nullable final Packed packed) {
        final Packed before = KEPT.getAndSet(index, packed);
        if (before != null) {
            BYTES.addAndGet(-before.bytes());
        }
    }

    private static synchronized void makeRoom() {
        for (int looked = 0; looked < SETS * 4 && BYTES.get() > MOST / 4 * 3; ++looked) {
            final int i = hand;
            hand = i + 1 & SETS * 2 - 1; // goes on where it stopped, so that everybody has the same time to be asked for
            final Packed kept = KEPT.get(i);
            if (kept != null) {
                if (kept.used) {
                    kept.used = false;
                } else {
                    replace(i, null);
                }
            }
        }
    }

    /** Any thread: nobody plays. */
    public static synchronized void clear() {
        for (int i = 0; i < SETS * 2 && BYTES.get() != 0L; ++i) {
            replace(i, null);
        }
    }

    private static long hash(final byte[] bytes, final int from, final int length) {
        long a = length * 0x9E3779B97F4A7C15L;
        long b = 0xC2B2AE3D27D4EB4FL;
        int at = from;
        final int end = from + length;
        for (; at + 16 <= end; at += 16) { // two chains, so that the processor can do both at once
            a = (a ^ (long) LONG.get(bytes, at)) * 0x9FB21C651E98DF25L;
            a ^= a >>> 32;
            b = (b ^ (long) LONG.get(bytes, at + 8)) * 0xD6E8FEB86659FD93L;
            b ^= b >>> 32;
        }
        for (; at < end; ++at) {
            a = (a ^ bytes[at]) * 0x9FB21C651E98DF25L;
        }
        a ^= Long.rotateLeft(b, 29);
        a = (a ^ a >>> 32) * 0xD6E8FEB86659FD93L;
        return a ^ a >>> 32;
    }

    /** For a test. */
    static long bytesKept() {
        return BYTES.get();
    }
}
