package weft.net;

import io.netty.channel.SingleThreadEventLoop;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.util.concurrent.EventExecutor;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The looks at real network threads. */
class LoopGroupTest {

    private static LoopLoad.Group group(final NioEventLoopGroup loops) {
        final List<SingleThreadEventLoop> list = new ArrayList<>();
        for (final EventExecutor loop : loops) {
            list.add((SingleThreadEventLoop) loop);
        }
        return new LoopLoad.Group(list.toArray(new SingleThreadEventLoop[0]), false);
    }

    /** One look. */
    private static void look(final LoopLoad.Group group) {
        for (int i = 0; i < 20; ++i) {
            group.tick();
        }
    }

    @Test
    void aBusyThreadIsSeen() throws Exception {
        final NioEventLoopGroup loops = new NioEventLoopGroup(2);
        try {
            final LoopLoad.Group group = group(loops);
            final SingleThreadEventLoop busy = group.next();
            busy.register(new NioSocketChannel()).sync();
            for (int i = 0; i < 6; ++i) {
                look(group);
                final long until = System.nanoTime() + 200_000_000L;
                busy.execute(() -> {
                    while (System.nanoTime() < until) {
                        Thread.onSpinWait();
                    }
                });
                Thread.sleep(210L);
            }
            look(group);
            final List<String> lines = group.describe();
            assertEquals(2, lines.size(), lines.toString());
            final int percent = Integer.parseInt(lines.get(1).replaceAll(".*?(\\d+) % busy.*", "$1"));
            assertTrue(percent > 50, lines.toString());
            for (int i = 0; i < 5; ++i) {
                assertTrue(group.next() != busy);
            }
        } finally { // its threads would keep a test run alive for ever
            loops.shutdownGracefully(0L, 1L, TimeUnit.SECONDS).sync();
        }
    }

    /** The server thread asks. Whatever has happened to a network thread must not end the server. */
    @Test
    void aThreadThatHasEnded() throws Exception {
        final NioEventLoopGroup loops = new NioEventLoopGroup(2);
        final LoopLoad.Group group = group(loops);
        group.next().register(new NioSocketChannel()).sync();
        look(group);
        loops.shutdownGracefully(0L, 1L, TimeUnit.SECONDS).sync();
        loops.terminationFuture().sync();
        look(group);
        look(group);
        group.describe();
        LoopLoad.cpuSinceLast();
        LoopLoad.cpuSinceLast();
    }

    /** As plugins make them for players that are not there. */
    @Test
    void aChannelWithNothingBehindIt() {
        assertEquals(0L, LoopLoad.waiting(null));
        assertEquals(0L, LoopLoad.waiting(new LocalChannel() {
            @Override
            public Unsafe unsafe() {
                return null;
            }
        }));
    }
}
