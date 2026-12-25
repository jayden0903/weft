package weft.net;

import io.netty.channel.SingleThreadEventLoop;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import weft.engine.ReadyTime;

/**
 * How long the network threads wait for a processor each time they have something to do. What a player sees and what he does passes through them, so other threads that take their processors make every answer
 * later, whatever the tick does.
 *
 * <p>On Linux the scheduler counts it, and each thread reads its own numbers. Elsewhere one of them is asked for a small job in every tick, and how late it comes counts.</p>
 */
public final class LoopWaits {

    private static final ThreadLocal<ReadyTime> OWN = ThreadLocal.withInitial(ReadyTime::ofThisThread);

    /** The numbers of all of them at about one moment, or the jobs of some ticks. */
    public static final class Reading {
        private final AtomicLong nanos = new AtomicLong();
        private final AtomicLong turns = new AtomicLong();
        private final AtomicInteger missing = new AtomicInteger();
        private int threads;
        /** Of threads that can not say it. */
        private final AtomicLong late = new AtomicLong();
        private final AtomicInteger jobs = new AtomicInteger();

        private void add() {
            final ReadyTime own = OWN.get();
            if (own != null) {
                this.nanos.addAndGet(Math.max(0L, own.nanos()));
                this.turns.addAndGet(own.turns());
            }
            this.missing.decrementAndGet();
        }

        public boolean isComplete() {
            return this.missing.get() == 0;
        }

        /** For systems that count nothing. Server thread, while a tick is at work: one thread each time. */
        public void ask(final int tick) {
            final List<SingleThreadEventLoop> loops = IS_COUNTED ? List.of() : LoopLoad.used();
            if (!loops.isEmpty()) {
                final long asked = System.nanoTime();
                send(loops.get(Math.floorMod(tick, loops.size())), () -> {
                    this.late.addAndGet(Math.min(MOST_LATE, System.nanoTime() - asked));
                    this.jobs.incrementAndGet();
                });
            }
        }
    }

    /** Nanoseconds. Who is later than that was not waiting for a processor, but busy with something. */
    private static final long MOST_LATE = 5_000_000L;

    private static final boolean IS_COUNTED = ReadyTime.ofThisThread() != null;

    private LoopWaits() {
    }

    /** Server thread. The threads answer when they come to it, see {@link Reading#isComplete}. */
    public static Reading read() {
        final Reading reading = new Reading();
        if (IS_COUNTED) {
            final List<SingleThreadEventLoop> loops = LoopLoad.used();
            reading.missing.set(reading.threads = loops.size());
            for (final SingleThreadEventLoop loop : loops) {
                if (!send(loop, reading::add)) {
                    reading.missing.decrementAndGet();
                }
            }
        }
        return reading;
    }

    private static boolean send(final SingleThreadEventLoop loop, final Runnable job) {
        try {
            loop.execute(job);
            return true;
        } catch (final RejectedExecutionException e) { // the thread has ended
            return false;
        }
    }

    /** What a turn waited between two readings, in nanoseconds, added up over pairs of them. */
    public static final class Mean {
        private long nanos;
        private long turns;

        public void add(final Reading before, final Reading after) {
            if (IS_COUNTED) {
                final long turns = after.turns.get() - before.turns.get();
                final long nanos = after.nanos.get() - before.nanos.get();
                if (before.isComplete() && after.isComplete() && before.threads == after.threads && turns > 0L && nanos >= 0L) { // else one has got its first player meanwhile or lost its last
                    this.nanos += nanos;
                    this.turns += turns;
                }
            } else {
                this.nanos += before.late.get();
                this.turns += before.jobs.get();
            }
        }

        public double nanos() {
            return this.turns == 0L ? 0.0 : (double)this.nanos / this.turns;
        }
    }
}
