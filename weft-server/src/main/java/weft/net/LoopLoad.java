package weft.net;

import io.netty.buffer.PooledByteBufAllocator;
import io.netty.channel.Channel;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.channel.SingleThreadEventLoop;
import java.lang.management.ManagementFactory;
import java.nio.channels.ClosedSelectorException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import javax.annotation.Nullable;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * How much the network threads have to do, looked at once a second, and which of them gets the next connection.
 *
 * <p>What a connection costs depends on the plugins that look at every packet and on what its player is doing, so the number
 * of players says little. The processor time of the threads counts all of that. A connection stays where it is for as long
 * as it is open: handlers of plugins rely on their event loop.</p>
 */
final class LoopLoad implements Runnable {

    private static final Logger LOGGER = LoggerFactory.getLogger("Weft");

    /** These many are always used, as in Paper. */
    private static final int USUAL = 4;
    /** How busy the threads should be, in the mean of them. Above it the next connection opens another one. */
    private static final double HEALTHY = 0.5;
    /** Threads that differ by less are equally busy, and the number of connections decides. */
    private static final double SAME = 0.05;
    private static final double FULL = 0.85;
    private static final long LATE = 250_000_000L; // ns
    private static final int TICKS = 20;
    private static final long SLOW = 1L << 20; // bytes

    private static final com.sun.management.ThreadMXBean THREADS = threads();

    /** Those of the server, null if somebody has turned the switch off. */
    private static volatile Group server;

    private final SingleThreadEventLoop loop;
    private volatile long thread; // its id, 0 as long as it has not run
    private long cpu = -1L;
    private volatile double busy; // of one core, smoothed over some seconds
    private volatile int before; // connections when that was looked at
    private final AtomicInteger given = new AtomicInteger(); // connections since then
    // one task that measures how long tasks wait
    private volatile long asked; // 0: none is on its way
    private volatile long waited;

    private LoopLoad(final SingleThreadEventLoop loop) {
        this.loop = loop;
    }

    /** The task that measures. */
    @Override
    public void run() {
        if (this.thread == 0L) {
            this.thread = Thread.currentThread().threadId();
        }
        this.waited = System.nanoTime() - this.asked;
        this.asked = 0L;
    }

    /** Asked by other threads. Netty may have closed the selector a moment ago: it makes a new one if the old one does not sleep any more. */
    private int registered() {
        try {
            return Math.max(0, this.loop.registeredChannels());
        } catch (final ClosedSelectorException e) {
            return this.before;
        }
    }

    private int connections() {
        return Math.max(this.registered(), this.before + this.given.get()); // several may be given away before the first one is registered
    }

    /** How long what is sent now has to wait for its turn, in ns. */
    private long delay(final long now) {
        final long asked = this.asked;
        return asked == 0L ? this.waited : Math.max(this.waited, now - asked);
    }

    private void sample(final long now, final long elapsed) {
        final int connections = this.registered();
        if (this.thread != 0L && THREADS != null) {
            final long cpu = THREADS.getThreadCpuTime(this.thread);
            if (this.cpu >= 0L && cpu >= this.cpu && elapsed > 0L) {
                final double share = Math.min(1.0, (double) (cpu - this.cpu) / elapsed);
                this.busy += (share - this.busy) * (share > this.busy ? 0.4 : 0.1); // a fight is noticed at once and forgotten slowly
            }
            this.cpu = cpu;
        }
        this.before = connections;
        this.given.set(0);
        if (connections != 0 && this.asked == 0L) {
            this.asked = now;
            try {
                this.loop.execute(this);
            } catch (final RejectedExecutionException e) { // the thread has ended
                this.asked = 0L;
            }
        } else if (connections == 0) {
            this.waited = 0L;
        }
    }

    private static com.sun.management.ThreadMXBean threads() {
        try {
            final java.lang.management.ThreadMXBean threads = ManagementFactory.getThreadMXBean();
            if (threads.isThreadCpuTimeSupported() && threads.isThreadCpuTimeEnabled() && threads instanceof final com.sun.management.ThreadMXBean known) {
                return known;
            }
        } catch (final Throwable e) {
            LOGGER.info("[weft-net] This Java does not tell the processor time of threads, network threads are opened by the number of players only");
        }
        return null;
    }

    /** All network threads of the server. */
    static final class Group {

        private final LoopLoad[] loops;
        private final boolean all; // the owner has chosen the number
        private final AtomicInteger turn = new AtomicInteger();
        private long last;
        private int ticks;
        private int late; // samples in a row
        private long warned;

        Group(final SingleThreadEventLoop[] loops, final boolean all) {
            this.loops = new LoopLoad[loops.length];
            for (int i = 0; i < loops.length; ++i) {
                this.loops[i] = new LoopLoad(loops[i]);
            }
            this.all = all;
            server = this;
        }

        /** Any thread, for a connection that has just come in. */
        SingleThreadEventLoop next() {
            final int length = this.loops.length;
            final double[] busy = new double[length];
            final int[] connections = new int[length];
            final int[] given = new int[length];
            for (int i = 0; i < length; ++i) {
                final LoopLoad load = this.loops[i];
                busy[i] = load.busy;
                connections[i] = load.connections();
                given[i] = load.given.get();
            }
            final int open = this.all ? length : open(sum(connections), sum(busy), NetLoops.playersPerThread(), length);
            final LoopLoad chosen = this.loops[choose(busy, connections, given, open, this.turn.getAndIncrement())];
            chosen.given.incrementAndGet();
            return chosen.loop;
        }

        /** Server thread, once per tick. */
        void tick() {
            if (++this.ticks < TICKS) {
                return;
            }
            this.ticks = 0;
            final long now = System.nanoTime();
            final long elapsed = this.last == 0L ? 0L : now - this.last;
            this.last = now;
            for (final LoopLoad load : this.loops) {
                load.sample(now, elapsed);
            }
            double most = 0.0;
            for (final LoopLoad load : this.loops) {
                most = Math.max(most, load.busy);
            }
            News.look(most);
            this.late = this.isFull(now) ? this.late + 1 : 0;
            if (this.late >= 10 && (this.warned == 0L || now - this.warned > 3_600_000_000_000L)) {
                this.warned = now;
                LOGGER.warn("[weft-net] The network threads are full, what players see is late by {}. /weft net shows more.", time(this.delay(now)));
            }
        }

        private long delay(final long now) {
            long most = 0L;
            for (final LoopLoad load : this.loops) {
                most = Math.max(most, load.delay(now));
            }
            return most;
        }

        private boolean isFull(final long now) {
            for (final LoopLoad load : this.loops) {
                if (load.busy > FULL && load.delay(now) > LATE) {
                    return true;
                }
            }
            return false;
        }

        List<String> describe() {
            final long now = System.nanoTime();
            final List<String> lines = new ArrayList<>();
            int used = 0;
            double sum = 0.0;
            for (final LoopLoad load : this.loops) {
                if (load.connections() != 0) {
                    ++used;
                    sum += load.busy;
                }
            }
            lines.add(String.format(Locale.ROOT, "%d of %d threads are in use, together %.2f cores; %s", used, this.loops.length, sum,
                this.all ? "the number was set by the owner" : "another one opens when they are half busy or for every " + NetLoops.playersPerThread() + " players"));
            for (int i = 0; i < this.loops.length; ++i) {
                final LoopLoad load = this.loops[i];
                if (load.connections() != 0) {
                    lines.add(String.format(Locale.ROOT, "thread %d: %d connections, %.0f %% busy, packets wait %s", i, load.connections(), 100.0 * load.busy, time(load.delay(now))));
                }
            }
            if (this.isFull(now)) {
                lines.add(this.all || used == this.loops.length
                    ? "Full: what players see comes late. Set netty-threads in spigot.yml higher, if the machine has cores to spare."
                    : "Full: what players see comes late. Players who join now get other threads, those who are here stay where they are until they join again. netty-threads in spigot.yml opens more of them from the start.");
            }
            return lines;
        }
    }

    /** Players whose line does not take what the server sends. As in Paper it is kept for them until they are gone, which the missing answer to a ping sees to. */
    private static List<String> slowLines() {
        final MinecraftServer server = MinecraftServer.getServer();
        if (server == null || server.getPlayerList() == null) {
            return List.of();
        }
        final List<String> lines = new ArrayList<>();
        for (final ServerPlayer player : List.copyOf(server.getPlayerList().players)) {
            final Channel channel = player.connection == null ? null : player.connection.connection.channel;
            final long waiting = waiting(channel);
            if (waiting > SLOW) {
                lines.add(String.format(Locale.ROOT, "%s has a slow connection: %.1f MB wait for it", player.getScoreboardName(), waiting / 1048576.0));
            }
        }
        return lines;
    }

    /** In bytes. Players that a plugin has made up have a channel without anything behind it. */
    static long waiting(@Nullable final Channel channel) {
        final Channel.Unsafe inside = channel == null ? null : channel.unsafe();
        final ChannelOutboundBuffer waiting = inside == null ? null : inside.outboundBuffer();
        return waiting == null ? 0L : waiting.totalPendingWriteBytes();
    }

    private static String time(final long nanos) {
        return nanos >= 1_000_000_000L ? String.format(Locale.ROOT, "%.1f s", nanos / 1.0E9) : String.format(Locale.ROOT, "%.1f ms", nanos / 1.0E6);
    }

    /** Server thread, at the end of every tick. */
    static void tick() {
        final Group group = server;
        if (group != null) {
            group.tick();
        }
    }

    /** Those with connections, for {@link LoopWaits}. Server thread. */
    static List<SingleThreadEventLoop> used() {
        final Group group = server;
        if (group == null) {
            return List.of();
        }
        final List<SingleThreadEventLoop> used = new ArrayList<>(group.loops.length);
        for (final LoopLoad load : group.loops) {
            if (load.registered() != 0) {
                used.add(load.loop);
            }
        }
        return used;
    }

    private static long cpuBefore;

    /** Server thread. */
    static long cpuSinceLast() {
        final Group group = server;
        if (group == null || THREADS == null) {
            return 0L;
        }
        long sum = 0L;
        for (final LoopLoad load : group.loops) {
            if (load.thread != 0L) {
                sum += Math.max(0L, THREADS.getThreadCpuTime(load.thread));
            }
        }
        final long since = sum - cpuBefore;
        cpuBefore = sum;
        return Math.max(0L, since);
    }

    static List<String> describe() {
        final Group group = server;
        final List<String> lines = group == null ? new ArrayList<>(List.of("The network threads are Paper's (-Dweft.nettyloops=false)")) : group.describe();
        lines.addAll(slowLines());
        lines.add(String.format(Locale.ROOT, "Netty's buffers: %.0f MB outside of the heap", PooledByteBufAllocator.DEFAULT.metric().usedDirectMemory() / 1048576.0));
        return lines;
    }

    // ---- the rules, without any thread

    /** How many of the threads may get a new connection. */
    static int open(final int connections, final double busy, final int perThread, final int length) {
        final int players = connections / perThread + 1;
        final int work = (int) (busy / HEALTHY) + 1;
        return Math.min(length, Math.max(USUAL, Math.max(players, work)));
    }

    /**
     * One of those that are open or have connections anyway: of those that are not even half busy the one with the fewest connections, since what they do at this moment says little.
     * Somebody who has just joined costs much for some seconds and then as much as everybody else, and a thread that has just been opened has only such. If all of them are busy the least busy one.
     * Connections that were given away since the last look count as much as the others do in the mean.
     */
    static int choose(final double[] busy, final int[] connections, final int[] given, final int open, final int turn) {
        final double each = sum(busy) / Math.max(1, sum(connections));
        final double[] expected = new double[busy.length];
        double least = Double.MAX_VALUE;
        for (int i = 0; i < busy.length; ++i) {
            expected[i] = busy[i] + given[i] * each;
            if (i < open || connections[i] != 0) {
                least = Math.min(least, expected[i]);
            }
        }
        final double most = Math.max(least + SAME, HEALTHY);
        int best = -1;
        for (int k = 0; k < busy.length; ++k) {
            final int i = Math.floorMod(turn + k, busy.length);
            if ((i < open || connections[i] != 0) && expected[i] <= most && (best < 0 || connections[i] < connections[best])) {
                best = i;
            }
        }
        return best;
    }

    private static int sum(final int[] values) {
        int sum = 0;
        for (final int value : values) {
            sum += value;
        }
        return sum;
    }

    private static double sum(final double[] values) {
        double sum = 0.0;
        for (final double value : values) {
            sum += value;
        }
        return sum;
    }
}
