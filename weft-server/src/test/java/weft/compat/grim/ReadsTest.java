package weft.compat.grim;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReadsTest {

    private static final class Own {
    }

    private static final Object[] LISTENERS = {new Own()};
    private static final Object SERVER = "server", CLIENT = "client", REGISTRIES = new Object();

    @BeforeAll
    static void on() {
        assumeTrue(Reads.SWITCH.enabled());
    }

    static ByteBuf packet(final int id, final int... rest) {
        final ByteBuf out = Unpooled.buffer();
        int left = id;
        while ((left & ~127) != 0) {
            out.writeByte(left & 127 | 128);
            left >>>= 7;
        }
        out.writeByte(left);
        for (final int one : rest) {
            out.writeByte(one);
        }
        return out;
    }

    private static @Nullable Reads about(final EmbeddedChannel channel, final ByteBuf packet) {
        return Reads.about(channel, packet, 5, LISTENERS, ReadsTest.class);
    }

    private static @Nullable Object find(final EmbeddedChannel channel, final ByteBuf packet, final Class<?> type, final Object server, final Object client, final Object registries) {
        final Reads reads = about(channel, packet);
        assertNotNull(reads);
        final Object found = reads.find(type, server, client, registries);
        reads.done();
        return found;
    }

    private static void keep(final EmbeddedChannel channel, final ByteBuf packet, final int read, final Object what) {
        final Reads reads = about(channel, packet);
        assertNotNull(reads);
        assertNull(reads.find(String.class, SERVER, CLIENT, REGISTRIES));
        packet.skipBytes(read);
        reads.keep(String.class, SERVER, CLIENT, REGISTRIES, what);
        reads.done();
    }

    /** Lets time pass until every memory is empty, so that the next test begins with nothing. */
    static void sweep(final EmbeddedChannel channel, final int times) {
        for (int i = 0; i < times; ++i) {
            channel.advanceTimeBy(Reads.SWEEP_MILLIS, TimeUnit.MILLISECONDS);
            channel.runScheduledPendingTasks();
        }
    }

    @Test
    void foundOnlyIfEverythingIsTheSame() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.freezeTime();
        final Object what = new Object();
        keep(channel, packet(300, 1, 2, 3), 4, what); // one byte is left over
        final ByteBuf again = packet(300, 1, 2, 3);
        assertSame(what, find(channel, again, String.class, SERVER, CLIENT, REGISTRIES));
        assertEquals(4, again.readerIndex());
        assertNull(find(channel, packet(300, 1, 2, 4), String.class, SERVER, CLIENT, REGISTRIES));
        assertNull(find(channel, packet(300, 1, 2), String.class, SERVER, CLIENT, REGISTRIES));
        assertNull(find(channel, packet(300, 1, 2, 3, 0), String.class, SERVER, CLIENT, REGISTRIES));
        assertNull(find(channel, packet(301, 1, 2, 3), String.class, SERVER, CLIENT, REGISTRIES));
        assertNull(find(channel, packet(300, 1, 2, 3), Integer.class, SERVER, CLIENT, REGISTRIES));
        assertNull(find(channel, packet(300, 1, 2, 3), String.class, "other", CLIENT, REGISTRIES));
        assertNull(find(channel, packet(300, 1, 2, 3), String.class, SERVER, "other", REGISTRIES));
        final ByteBuf other = packet(300, 1, 2, 3);
        assertNull(find(channel, other, String.class, SERVER, CLIENT, new Object()));
        assertEquals(0, other.readerIndex());
        sweep(channel, 5);
    }

    @Test
    void whatMustAlwaysBeRead() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        assertNull(about(channel, packet(5, 1)), "the player himself");
        assertNull(Reads.about(channel, packet(6, 1), -1, LISTENERS, ReadsTest.class), "a player without a number");
        assertNull(Reads.about("no channel", packet(6, 1), 5, LISTENERS, ReadsTest.class));
        assertNull(Reads.about(channel, "no buffer", 5, LISTENERS, ReadsTest.class));
        assertNull(about(channel, Unpooled.buffer()));
        assertNull(about(channel, Unpooled.wrappedBuffer(new byte[]{-1, -1})));
        assertNull(about(channel, Unpooled.wrappedBuffer(new byte[]{-1, -1, -1, -1, -1, 1, 1})));
        assertNull(about(channel, packet(6, new int[Reads.MAX_BYTES])));
        assertNotNull(about(channel, packet(-6, 1))).done();
    }

    private static Reads assertNotNull(final @Nullable Reads reads) {
        org.junit.jupiter.api.Assertions.assertNotNull(reads);
        return reads;
    }

    @Test
    void notWhenSomebodyElseListens() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Object[] foreign = {new Own(), "a class of another loader"};
        assertNull(Reads.about(channel, packet(6, 1), 5, foreign, ReadsTest.class));
        final Object[] anonymous = {new Object() {
        }};
        assertNull(Reads.about(channel, packet(6, 1), 5, anonymous, ReadsTest.class));
        assertNotNull(about(channel, packet(6, 1))).done();
    }

    @Test
    void goneWithoutUseAndWhenTheConnectionCloses() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.freezeTime();
        final EmbeddedChannel closes = new EmbeddedChannel();
        closes.freezeTime();
        keep(channel, packet(7, 1), 2, "a");
        for (int i = 0; i < 10; ++i) {
            sweep(channel, 1);
            assertSame("a", find(channel, packet(7, 1), String.class, SERVER, CLIENT, REGISTRIES), "it is used");
        }
        sweep(channel, 2);
        assertNull(find(channel, packet(7, 1), String.class, SERVER, CLIENT, REGISTRIES));
        keep(channel, packet(9, 1), 2, "c"); // the first asks for the sweep, and a loop of tests ends with its channel
        keep(closes, packet(8, 1), 2, "b");
        assertSame("b", find(channel, packet(8, 1), String.class, SERVER, CLIENT, REGISTRIES));
        closes.close();
        sweep(channel, 1);
        assertNull(find(channel, packet(8, 1), String.class, SERVER, CLIENT, REGISTRIES));
        assertSame("c", find(channel, packet(9, 1), String.class, SERVER, CLIENT, REGISTRIES));
        sweep(channel, 5);
    }

    @Test
    void contentIsForAllEntities() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.freezeTime();
        final Reads first = assertNotNull(about(channel, packet(1000, 4, 4, 4)));
        assertNull(first.findContent(Long.class, SERVER, CLIENT, REGISTRIES));
        first.done();
        final ByteBuf packet = packet(1000, 4, 4, 4);
        final Reads second = assertNotNull(about(channel, packet));
        assertNull(second.findContent(Long.class, SERVER, CLIENT, REGISTRIES), "it was never said that it can be read");
        packet.skipBytes(4); // one byte is left over
        second.keepContent(Long.class, SERVER, CLIENT, REGISTRIES);
        second.done();
        final ByteBuf other = packet(3, 4, 4, 4);
        final Reads third = assertNotNull(about(channel, other));
        assertArrayEquals(new byte[]{4, 4, 4}, third.findContent(Long.class, SERVER, CLIENT, REGISTRIES));
        assertEquals(3, third.id());
        assertEquals(3, other.readerIndex());
        third.done();
        sweep(channel, 80);
        final Reads last = assertNotNull(about(channel, packet(3, 4, 4, 4)));
        assertNull(last.findContent(Long.class, SERVER, CLIENT, REGISTRIES));
        last.done();
    }
}
