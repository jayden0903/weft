package weft.area;

import com.mojang.logging.LogUtils;
import java.lang.management.ThreadMXBean;
import java.util.Arrays;
import java.util.concurrent.locks.LockSupport;
import org.slf4j.Logger;
import weft.ScaleTest;
import weft.Weft;

/**
 * The main thread and the {@link AreaThread}s. One {@link Work} at a time: the main thread publishes it, takes part, waits until it is over
 * and withdraws it.
 *
 * <ul>
 * <li>{@code -Dweft.threads=n} number of threads besides the main thread</li>
 * <li>{@code -Dweft.scale=0,1,3} another number every second, to see what they are worth ({@link ScaleTest})</li>
 * <li>{@code -Dweft.spinMicros=n} how long a thread keeps looking for the next work before it sleeps</li>
 * </ul>
 */
public final class Crew {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final int CORES = Runtime.getRuntime().availableProcessors();
    /**
     * How many threads the server starts besides the main thread, if it starts any. One processor stays free for the network: measured on 4 virtual processors of an EPYC, a third
     * thread gave nothing to 60 players far apart (2.02 and 2.08 times as fast) and made a town of 200 slower than no thread at all (1.11 and 0.80).
     */
    public static final int THREADS = Weft.SCALE ? ScaleTest.MOST : Integer.getInteger("weft.threads", Math.min(7, CORES - (CORES >= 4 ? 2 : 1)));
    /** So long the threads stay awake at most while they are {@link #held}: if a listener hangs, they do not use up the machine. Who publishes work wakes them anyway. */
    private static final long HELD_NANOS = 5_000_000L;
    private static final long SPIN_NANOS = CORES <= THREADS ? 0L : Long.getLong("weft.spinMicros", 30L) * 1_000L;

    /** Threads that only take part while others wait for the main thread, see {@link #relieve}. With areas only. */
    public static final int SPARES = Weft.SCALE || !Areas.ENABLED ? 0 : Integer.getInteger("weft.spares", 2);
    /** How many threads have been waiting for the main thread for longer than it takes to wake another one. */
    private static final java.util.concurrent.atomic.AtomicInteger WAITING = new java.util.concurrent.atomic.AtomicInteger();

    private static final AreaThread[] NONE = new AreaThread[0];

    /** The threads do not go to sleep between two works. Costs them the time of a core each. */
    private static volatile boolean held;
    /** Writing it publishes everything the main thread did before to the others. */
    private static volatile Work current;
    private static volatile AreaThread[] started = NONE;
    /** Those that take part: the first ones of {@link #started}. */
    private static volatile AreaThread[] threads = NONE;

    // written by the main thread only, and before any work is published
    private static Thread owner;
    private static int lastId;

    private Crew() {
    }

    // ---- threads. Main thread only

    /** The calling thread becomes the main thread, the only one that may publish work. */
    public static void start(final int count) {
        final AreaThread[] started = new AreaThread[count <= 0 ? 0 : count + SPARES];
        for (int i = 0; i < started.length; ++i) {
            started[i] = new AreaThread(i);
        }
        owner = Thread.currentThread();
        Crew.started = started;
        threads = Arrays.copyOf(started, Math.max(0, count));
        for (final AreaThread thread : started) {
            thread.start();
        }
        if (started.length != 0) {
            LOGGER.info("Weft is using {} threads besides the server thread", threads.length);
        }
    }

    public static void stop() {
        held = false;
        final AreaThread[] stopped = started;
        threads = started = NONE;
        for (final AreaThread thread : stopped) {
            wake(thread);
        }
    }

    /** From now on only so many threads take part, the others sleep. Not while there is work. */
    public static void use(final int count) {
        threads = Arrays.copyOf(started, Math.min(count, started.length - Math.min(started.length, SPARES)));
    }

    /** Whether this is the main thread of the crew. */
    public static boolean isOwner() {
        return Thread.currentThread() == owner;
    }

    /** Number of threads that take part, with the main thread. */
    public static int parallelism() {
        return threads.length + 1;
    }

    /** For state that each thread has for itself: 0 for the main thread, then up to {@link #parallelism()} - 1. */
    public static int slot() {
        return Thread.currentThread() instanceof final AreaThread thread ? thread.index + 1 : 0;
    }

    /** Those that take part, without the main thread. Do not write into it. */
    public static AreaThread[] threads() {
        return threads;
    }

    // ---- work. Main thread only

    public static boolean isBusy() {
        return current != null;
    }

    /** Shows the work to all threads and wakes up to {@code wake} of them. */
    public static void publish(final Work work, final int wake) {
        if (current != null || Thread.currentThread() != owner) {
            throw new IllegalStateException("Work has to be published by the main thread, and not inside of other work");
        }
        work.id = ++lastId == 0 ? ++lastId : lastId; // 0 means "no work yet" to a thread
        current = work;
        final AreaThread[] helpers = threads;
        for (int i = 0; i < Math.min(helpers.length, wake); ++i) {
            wake(helpers[i]);
        }
    }

    /** Nobody begins with the work any more. Those that are at it have to be waited for before. */
    public static void withdraw() {
        current = null;
    }

    /**
     * Wakes the threads and keeps them awake until {@link #release}, for work that follows soon. It takes 10 us until a thread is awake, and
     * 3 to 5 us of the thread that wakes it. So the main thread wakes one, and that one the others.
     */
    public static void hold() {
        held = true;
        wakeAll(true);
    }

    public static void release() {
        held = false;
    }

    // ---- of the threads

    static void run(final AreaThread thread) {
        int seen = 0;
        while (isRunning(thread)) {
            final int id = workOnce(thread, seen);
            if (id != seen) {
                seen = id;
            } else {
                await(thread, seen);
            }
        }
    }

    // a method of its own, so that a parked thread holds no reference to the last work (and through it to a world)
    private static int workOnce(final AreaThread thread, final int seen) {
        final Work work = current;
        if (work == null || !takesPart(thread)) {
            return seen;
        }
        final int id = work.id; // before the work: afterwards the object may already stand for the next one
        if (id != seen) {
            work.work();
        }
        return id;
    }

    private static boolean hasWork(final AreaThread thread, final int seen) {
        final Work work = current;
        return work != null && work.id != seen && takesPart(thread);
    }

    private static boolean takesPart(final AreaThread thread) {
        return mayGoOn(thread);
    }

    /**
     * Asked by a thread before it takes the next area or piece of a {@link Work}. A spare one goes back to sleep when those that it stands in for are back, so that there are never more
     * at work for long than the server was given.
     */
    public static boolean mayGoOn(final AreaThread thread) {
        final int number = threads.length;
        return thread.index < number || thread.index >= started.length - SPARES && thread.index - (started.length - SPARES) < WAITING.get();
    }

    /** A thread has been waiting for the main thread for a while (1), or goes on (-1). Its core is free meanwhile: wakes a spare thread. Any thread. */
    public static void relieve(final int change) {
        final int waiting = WAITING.addAndGet(change);
        final int spare = started.length - SPARES + waiting - 1;
        if (change > 0 && waiting <= SPARES && spare >= 0 && spare < started.length && current != null) {
            wake(started[spare]);
        }
    }

    private static boolean isRunning(final AreaThread thread) {
        final AreaThread[] started = Crew.started;
        return thread.index < started.length && started[thread.index] == thread;
    }

    private static void await(final AreaThread thread, final int seen) {
        final long start = System.nanoTime();
        for (long waited; (waited = System.nanoTime() - start) < SPIN_NANOS || held && waited < HELD_NANOS; ) {
            if (hasWork(thread, seen)) {
                return;
            }
            Thread.onSpinWait();
        }
        // first announce, then look again: either this thread sees what changed or the main thread sees the flag
        thread.parked = true;
        if (!hasWork(thread, seen) && (!held || System.nanoTime() - start >= HELD_NANOS) && isRunning(thread)) {
            LockSupport.park(thread);
        }
        thread.parked = false;
        if (held) {
            wakeAll(false);
        }
    }

    private static void wakeAll(final boolean onlyOne) {
        for (final AreaThread thread : threads) {
            if (wake(thread) && onlyOne) {
                return;
            }
        }
    }

    /** Called after the work was published. Returns whether it had to be woken. */
    private static boolean wake(final AreaThread thread) {
        final boolean parked = thread.parked;
        if (parked) {
            LockSupport.unpark(thread);
        }
        return parked;
    }

    // ---- to look at

    /** The CPU time of all threads but the main thread so far, in nanoseconds. */
    public static long cpuNanos(final ThreadMXBean beans) {
        long sum = 0L;
        for (final AreaThread thread : started) {
            sum += Math.max(0L, beans.getThreadCpuTime(thread.threadId()));
        }
        return sum;
    }

    /** Writes the stack of every thread to the log, with its area and its turn. */
    public static void log(final String why) {
        for (final AreaThread thread : threads) {
            final Exception where = new Exception("Stack of " + thread.getName() + ", area " + thread.weft$here.area + ", " + thread.weft$here.turn);
            where.setStackTrace(thread.getStackTrace());
            LOGGER.error(why, where);
        }
    }
}
