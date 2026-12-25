package weft.net;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.util.concurrent.FastThreadLocal;

/**
 * One direct buffer per network thread, for a packet that a handler only looks at: of the kind that the allocator gives, but used again and again. The way through the pool
 * and back costs more than to fill it.
 */
final class Lent {

    private static final int USUAL = 256;
    private static final int KEPT = 32 * 1024;
    private static final FastThreadLocal<ByteBuf> BUFFER = new FastThreadLocal<>() {
        @Override
        protected void onRemoval(final ByteBuf buffer) {
            if (buffer != null) {
                buffer.release();
            }
        }
    };

    private Lent() {
    }

    /** An empty buffer like a new one. It belongs to the caller, who may pass it on instead of giving it back. */
    static ByteBuf take(final ByteBufAllocator alloc, final int bytes) {
        final ByteBuf kept = BUFFER.get();
        if (kept == null || kept.alloc() != alloc) {
            return alloc.directBuffer(Math.max(bytes, USUAL));
        }
        BUFFER.set(null); // whoever looks at the packet may write one to somebody else, who gets another buffer
        return kept.clear().markReaderIndex().markWriterIndex();
    }

    static void back(final ByteBuf buffer) {
        if (buffer.refCnt() == 1 && buffer.capacity() <= KEPT && buffer.isDirect() && BUFFER.get() == null) {
            BUFFER.set(buffer);
        } else {
            buffer.release(); // somebody has kept it, so it is his now
        }
    }
}
