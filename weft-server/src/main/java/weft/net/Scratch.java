package weft.net;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.UnpooledHeapByteBuf;
import io.netty.util.concurrent.FastThreadLocal;

/**
 * One buffer on the heap per thread, for bytes that are copied out at once. The pooled allocator would do as well, but it reserves 4 MB on the
 * heap for every thread that asks it for such a buffer once, and G1 gives a region of its own to each of these arrays.
 */
final class Scratch {

    private static final int USUAL = 256;
    private static final int KEPT = 32 * 1024; // a longer array was for a rare packet and goes
    private static final FastThreadLocal<ByteBuf> BUFFER = new FastThreadLocal<>();

    private Scratch() {
    }

    /** An empty buffer, for this thread only and until {@link #back}. Whoever needs another buffer while writing gets it from {@code alloc}. */
    static ByteBuf take(final ByteBufAllocator alloc) {
        final ByteBuf kept = BUFFER.get();
        if (kept == null || kept.alloc() != alloc) {
            return new UnpooledHeapByteBuf(alloc, USUAL, Integer.MAX_VALUE);
        }
        BUFFER.set(null); // an encoder that encodes another packet gets its own
        return kept.clear();
    }

    /** Nobody may keep the buffer or a part of it. */
    static void back(final ByteBuf buffer) {
        if (buffer.capacity() <= KEPT && buffer.refCnt() == 1) {
            BUFFER.set(buffer);
        }
    }
}
