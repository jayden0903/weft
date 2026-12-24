package weft.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.PooledByteBufAllocator;
import org.junit.jupiter.api.Test;

class ScratchTest {

    @Test
    void takesNothingFromThePool() {
        final PooledByteBufAllocator alloc = new PooledByteBufAllocator(true);
        final ByteBuf first = Scratch.take(alloc);
        first.writeInt(7);
        final ByteBuf nested = Scratch.take(alloc);
        assertNotSame(first, nested, "an encoder that encodes another packet");
        nested.writeInt(8);
        Scratch.back(nested);
        assertEquals(7, first.readInt());
        Scratch.back(first);
        final ByteBuf again = Scratch.take(alloc);
        assertSame(first, again);
        assertEquals(0, again.readableBytes());
        assertSame(alloc, again.alloc());
        again.writeZero(100_000);
        Scratch.back(again);
        assertNotSame(again, Scratch.take(alloc), "too long to be kept");
        assertEquals(0, alloc.metric().usedHeapMemory());
        assertEquals(0, alloc.metric().usedDirectMemory());
    }
}
