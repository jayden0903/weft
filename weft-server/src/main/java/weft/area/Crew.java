package weft.area;

import javax.annotation.Nullable;
import com.mojang.logging.LogUtils;
import java.lang.management.ThreadMXBean;
import java.util.Arrays;
import java.util.concurrent.locks.LockSupport;
import org.slf4j.Logger;
import weft.Picture;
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
    /**
     * So many of them, with the main thread, work together in one place. Areas far from each other are worth the last core too, but the threads of a team wait for each other: if one of
     * them loses its core to the network, all of them stand still.
     */
    private static final int MOST_OF_A_TEAM = Integer.getInteger("weft.team.threads", Weft.SCALE ? Integer.MAX_VALUE : Math.max(2, CORES - 1));
    /** So long the threads stay awake at most while they are {@link #held}: if the main thread waits for a chunk or a listener hangs, those that make the chunk need the cores. Who publishes work wakes them anyway. */
    private static final long HELD_NANOS = 5_000_000L;
    private static final long SPIN_NANOS = CORES <= THREADS ? 0L : Long.getLong("weft.spinMicros", 30L) * 1_000L;

    /** Threads that only take part while others wait for the main thread, see {@link #relieve}. With areas only. */
    public static final int SPARES = Weft.SCALE || !Areas.ENABLED ? 0 : Integer.getInteger("weft.spares", 2);
    /** How many threads have been waiting for the main thread for longer than it takes to wake another one. */
    private static final java.util.concurrent.atomic.AtomicInteger WAITING = new java.util.concurrent.atomic.AtomicInteger();

    private static final AreaThread[] NONE = new AreaThread[0];
    private static final long FOR_EVER = Long.MAX_VALUE;
    /** {@code System.nanoTime} can be negative. */
    private static final long ORIGIN = System.nanoTime();

    /** So many threads do not go to sleep between two works, until this time or until {@link #release}. Costs them the time of a core each. */
    private static volatile int held;
    private static volatile long heldUntil;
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
        weft.Counts.preferFastCores();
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
        held = kept = 0;
        beside = null;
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

    /** How many of them, with the main thread, work together on what is in one place. */
    public static int teamSize() {
        return Math.min(parallelism(), MOST_OF_A_TEAM);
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
        final long start = publishedAt = Picture.start();
        publishedKind = Picture.ON ? kindOf(work) : 0;
        current = work;
        final AreaThread[] helpers = threads;
        for (int i = 0; i < Math.min(helpers.length, wake); ++i) {
            wake(helpers[i]);
        }
        Picture.end(Picture.Piece.PUBLISH, publishedKind, start);
    }

    /** What the threads look at before {@link #current}, and beside it. */
    @Nullable private static volatile Work beside;

    /**
     * For work that the other threads do while the main thread goes on with something of its own, which it cannot share: they begin at once, before they take part in anything that is published
     * meanwhile, and the main thread comes to it when it is done with that, and waits for those that are still at it. Nobody is woken: that is for {@link #keep}. Main thread only.
     *
     * @return whether the others do it. If not, nothing has happened and the caller does it itself, at the place where it always was
     */
    public static boolean beside(final Work work) {
        if (threads.length == 0 || beside != null || Thread.currentThread() != owner) {
            return false;
        }
        work.id = ++lastId == 0 ? ++lastId : lastId;
        beside = work;
        return true;
    }

    /** Nobody begins with it any more, and nobody is in it. */
    static void over(final Work work) {
        if (beside == work) {
            beside = null;
        }
    }

    /** For the {@link Picture}. Main thread. */
    private static long publishedAt;
    private static int publishedKind;

    private static int kindOf(final Work work) {
        final String name = work.getClass().getName();
        return name.contains("TrackerPass") ? 1 : name.contains("ChunkSends") ? 2 : name.contains("Team") ? 3 : name.contains("AheadLoop") ? 4 : name.contains("AreaWork") ? 5 : 6;
    }

    /** A thread by its index, or null. For the {@link Picture}. */
    @Nullable
    public static AreaThread started(final int index) {
        final AreaThread[] started = Crew.started;
        return index < started.length ? started[index] : null;
    }

    /** Nobody begins with the work any more. Those that are at it have to be waited for before. */
    public static void withdraw() {
        current = null;
        Picture.end(Picture.Piece.WORK, publishedKind, publishedAt);
        publishedAt = 0L;
    }

    /**
     * Wakes the threads and keeps them awake until {@link #release}, for work that follows soon. It takes 10 us until a thread is awake, and
     * 3 to 5 us of the thread that wakes it. So the main thread wakes one, and that one the others.
     */
    public static void hold() {
        hold(threads.length);
    }

    /** What held threads do until their work comes. */
    public interface Waiting {

        /** A piece of less than a microsecond or so. False if there is none left. The slot is that of {@link Crew#slot()}. */
        boolean next(int slot);
    }

    @Nullable private static volatile Waiting waiting;

    /** The same for the first ones only. */
    public static void hold(final int count) {
        hold(count, null);
    }

    public static void hold(final int count, @Nullable final Waiting work) {
        if (SPIN_NANOS != 0L) {
            waiting = work;
            heldUntil = FOR_EVER;
            held = Math.max(count, kept);
            wakeAll(true);
        }
    }

    /** {@link #hold} for work that will probably follow within this time. If it does not, the threads sleep again. Nothing if they have no core of their own. */
    public static void expectWork(final long nanos) {
        if (SPIN_NANOS != 0L && threads.length != 0) {
            waiting = null;
            heldUntil = Math.min(System.nanoTime() + nanos - ORIGIN, FOR_EVER - 1L);
            held = threads.length;
            wakeAll(true);
        }
    }

    /** Whether every thread has a core of its own. If not, one that waits awake keeps another one from its work. */
    public static boolean haveOwnCores() {
        return SPIN_NANOS != 0L;
    }

    public static void release() {
        waiting = null;
        if (kept != 0) {
            heldUntil = FOR_EVER;
        }
        held = kept;
    }

    /** So many stay awake whatever {@link #release} says. Main thread. */
    private static int kept;

    /**
     * The first {@code count} threads stay awake until {@link #keep keep(0)}, from the first piece of a crowd to the last: between two of them there are only a few microseconds, and waking a thread takes
     * longer than most pieces.
     */
    public static void keep(final int count) {
        kept = SPIN_NANOS == 0L ? 0 : Math.min(count, threads.length);
        if (kept == 0) {
            release();
        } else {
            hold(kept);
        }
    }

    @Nullable private static volatile Runnable aside;

    /** A small job for one thread that has no work now. Nobody may rely on it: it is run soon, later or never. Main thread. */
    public static void aside(final Runnable job) {
        if (threads.length != 0) {
            aside = job;
            wake(threads[0]);
        }
    }

    /** By the thread that was woken first: wakes the others of the first {@code count}, whether they are held or not. */
    public static void spread(final int count) {
        final AreaThread[] helpers = threads;
        for (int i = 0; i < Math.min(helpers.length, count); ++i) {
            wake(helpers[i]);
        }
    }

    /** Whether somebody has called {@link #hold}, who also is going to {@link #release} them. */
    public static boolean isHolding() {
        return held > 0 && heldUntil == FOR_EVER;
    }

    // ---- of the threads

    static void run(final AreaThread thread) {
        int seen = 0;
        while (isRunning(thread)) {
            besideOnce(thread);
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
            final long start = Picture.start();
            work.work();
            Picture.end(Picture.Piece.IN, Picture.ON ? kindOf(work) : 0, start);
        }
        return id;
    }

    // for the same reason
    private static void besideOnce(final AreaThread thread) {
        final Work work = beside;
        if (work != null && work.id != thread.seenBeside && takesPart(thread)) {
            thread.seenBeside = work.id;
            final long start = Picture.start();
            work.work();
            Picture.end(Picture.Piece.IN, Picture.ON ? kindOf(work) : 0, start);
        }
    }

    private static boolean hasWork(final AreaThread thread, final int seen) {
        final Work work = current;
        if (work != null && work.id != seen && takesPart(thread)) {
            return true;
        }
        final Work besides = beside;
        return besides != null && besides.id != thread.seenBeside && takesPart(thread);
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
        final long looks = Picture.start();
        for (long waited; (waited = System.nanoTime() - start) < SPIN_NANOS || waited < HELD_NANOS && isHeld(thread); ) {
            if (hasWork(thread, seen)) {
                Picture.end(Picture.Piece.AWAIT, 0, looks);
                return;
            }
            if (aside != null && thread.index == 0) {
                runAside();
            } else if (!waits(thread)) {
                Thread.onSpinWait();
            }
        }
        // first announce, then look again: either this thread sees what changed or the main thread sees the flag
        thread.parked = true;
        if (!hasWork(thread, seen) && (!isHeld(thread) || System.nanoTime() - start >= HELD_NANOS) && isRunning(thread) && (aside == null || thread.index != 0)) {
            final long sleeps = Picture.next(Picture.Piece.AWAIT, 0, looks);
            LockSupport.park(thread);
            Picture.end(Picture.Piece.PARK, 0, sleeps);
        }
        thread.parked = false;
        if (isHeld(thread)) {
            wakeAll(false);
        }
    }

    /** Whether the thread with this {@link #slot} should do the {@link #aside small job} before it goes on with a work that others share. */
    public static boolean isAsideFor(final int slot) {
        return slot == 1 && aside != null;
    }

    /** By that thread. */
    public static void runAside() {
        final Runnable job = aside;
        aside = null; // only this thread takes one
        if (job != null) {
            final long start = Picture.start();
            job.run();
            Picture.end(Picture.Piece.ASIDE, 0, start);
        }
    }

    // a method of its own for the same reason as above
    private static boolean waits(final AreaThread thread) {
        final Waiting work = waiting;
        return work != null && isHeld(thread) && work.next(thread.index + 1);
    }

    private static void wakeAll(final boolean onlyOne) {
        for (final AreaThread thread : threads) {
            if (isHeld(thread) && wake(thread) && onlyOne) {
                return;
            }
        }
    }

    private static boolean isHeld(final AreaThread thread) {
        return thread.index < held && (heldUntil == FOR_EVER || System.nanoTime() - ORIGIN < heldUntil);
    }

    /** Called after the work was published. Returns whether it had to be woken. */
    private static boolean wake(final AreaThread thread) {
        final boolean parked = thread.parked;
        if (parked) {
            final long start = Picture.start();
            LockSupport.unpark(thread);
            Picture.end(Picture.Piece.WAKE, thread.index + 1, start);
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
