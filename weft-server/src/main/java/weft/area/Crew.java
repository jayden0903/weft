package weft.area;

import javax.annotation.Nullable;
import com.mojang.logging.LogUtils;
import java.lang.management.ThreadMXBean;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.locks.LockSupport;
import org.slf4j.Logger;
import weft.Picture;
import weft.ScaleTest;
import weft.Weft;
import weft.state.AreaState;
import weft.state.TurnState;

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

    private static final int CORES = Defaults.CORES;
    /**
     * How many threads run the tick beside the main thread, from the start of the server to its end, see {@link Defaults}. One processor stays free for the network: measured on 4 virtual processors of an
     * EPYC, a third thread gave nothing to 60 players far apart (2.02 and 2.08 times as fast) and made a town of 200 slower than no thread at all (1.11 and 0.80).
     */
    public static final int THREADS = Weft.SCALE ? ScaleTest.MOST : Integer.getInteger("weft.threads", Defaults.HELPERS);
    /**
     * So many of them, with the main thread, work together in one place. Areas far from each other are worth the last core too, but the threads of a team wait for each other: if one of
     * them loses its core to the network, all of them stand still.
     */
    private static final int MOST_OF_A_TEAM = Integer.getInteger("weft.team.threads", Weft.SCALE ? Integer.MAX_VALUE : Defaults.TEAM);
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
    /** So many threads take part, whether they are away or not. */
    private static int given;
    /** See {@link #sendAway}. */
    private static boolean away;
    /** How often somebody was woken, for the checks. Main thread and whoever wakes the others. */
    private static final java.util.concurrent.atomic.LongAdder WOKEN = Weft.VERIFY ? new java.util.concurrent.atomic.LongAdder() : null;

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
        given = Math.max(0, count);
        away = false;
        threads = Arrays.copyOf(started, given);
        for (final AreaThread thread : started) {
            thread.start();
        }
        if (started.length != 0 && !Areas.ENABLED) { // with areas OneThread says it
            LOGGER.info("Weft is using {} threads besides the server thread", threads.length);
        }
    }

    public static void stop() {
        held = kept = 0;
        besides = NOTHING;
        final AreaThread[] stopped = started;
        threads = started = NONE;
        given = 0;
        away = false;
        for (final AreaThread thread : stopped) {
            wake(thread);
        }
        final Runnable left = errand;
        if (left != null) { // twice does no harm, not at all would
            left.run();
        }
    }

    /** From now on only so many threads take part, the others sleep. Not while there is work. */
    public static void use(final int count) {
        given = Math.min(count, started.length - Math.min(started.length, SPARES));
        away = false;
        threads = Arrays.copyOf(started, given);
    }

    /**
     * There is nothing to share from now on (true), or there is again. While they are away everything goes as if there were none: {@link #parallelism} is 1, nobody is woken or stays awake, and whoever
     * has a piece for them does it itself. So the processors belong to the network and to the chunks. Main thread, not while there is work.
     */
    static void sendAway(final boolean now) {
        if (away == now) {
            return;
        }
        away = now;
        keep(0);
        threads = now ? NONE : Arrays.copyOf(started, given);
    }

    static boolean areAway() {
        return away;
    }

    /** Number of threads that take part as soon as there is something to share, with the main thread. */
    static int given() {
        return given + 1;
    }

    /** With {@code -Dweft.verify=true}: how often a thread was woken so far. */
    static long woken() {
        return WOKEN.sum();
    }

    /** Whether there is nobody but the server thread, now and later. */
    static boolean isEmpty() {
        return started.length == 0;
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

    private static final Beside[] NOTHING = {};
    /** More at once than anybody needs: whoever puts pieces down and does not end leaves them here. */
    private static final int MOST_BESIDE = 8;
    /** What the threads look at before {@link #current}, and beside it, in the order in which it was put down. Never written into, always replaced. */
    private static volatile Beside[] besides = NOTHING;

    /**
     * For work that the other threads do while the main thread goes on with something of its own, which it cannot share: they begin at once, before they take part in anything that is published
     * meanwhile, and the main thread comes to it when it is done with that, and waits for those that are still at it. Nobody is woken: that is for {@link #keep}. Main thread only.
     *
     * <p>There can be several at a time: a thread takes pieces of the first one that has any. {@link Beside#leave} ends each of them.</p>
     *
     * @return whether the others do it. If not, nothing has happened and the caller does it itself, at the place where it always was
     */
    public static boolean beside(final Beside work) {
        final Beside[] before = besides;
        if (threads.length == 0 || before.length == MOST_BESIDE || Thread.currentThread() != owner) {
            return false;
        }
        work.id = ++lastId == 0 ? ++lastId : lastId;
        final Beside[] after = Arrays.copyOf(before, before.length + 1);
        after[before.length] = work;
        besides = after;
        return true;
    }

    /** Small pieces of which every thread takes some before it goes on with anything else. */
    public interface Pieces {

        /** Whether there is one that nobody has begun with. */
        boolean has();

        /** Takes them until there are none left. By a thread that is in no area. */
        void take();
    }

    @Nullable private static volatile Pieces pieces;

    /** Any thread. Nobody is woken. Null when they are over: whoever is at one of them has to be waited for by whoever offered them. */
    public static void offer(@Nullable final Pieces offered) {
        pieces = offered;
    }

    private static boolean takePieces() {
        final Pieces offered = pieces;
        if (offered == null || !offered.has()) {
            return false;
        }
        offered.take();
        return true;
    }

    private static boolean hasPieces() {
        final Pieces offered = pieces;
        return offered != null && offered.has();
    }

    /** Whether another one of them has a piece that nobody has begun with. Any thread. */
    static boolean hasBeside(final Beside than) {
        for (final Beside work : besides) {
            if (work != than && work.hasPieces()) {
                return true;
            }
        }
        return hasPieces();
    }

    /** Nobody begins with it any more, and nobody is in it. */
    static void over(final Beside work) {
        final Beside[] before = besides;
        for (int i = 0; i < before.length; ++i) {
            if (before[i] == work) {
                if (before.length == 1) {
                    besides = NOTHING;
                } else {
                    final Beside[] after = Arrays.copyOf(before, before.length - 1);
                    System.arraycopy(before, i + 1, after, i, after.length - i);
                    besides = after;
                }
                return;
            }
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

    /** Those that are held stay awake for this long only, unless somebody holds them again. */
    static void holdFor(final long nanos) {
        if (isHolding() && kept == 0) {
            heldUntil = Math.min(System.nanoTime() + nanos - ORIGIN, FOR_EVER - 1L);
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

    /** A small job each for the first threads. */
    private static final AtomicReferenceArray<Runnable> ASIDE = new AtomicReferenceArray<>(3);

    /** A small job for one thread that has no work now. Nobody may rely on it: it is run soon, later or never. Main thread. */
    public static void aside(final Runnable job) {
        aside(job, 0);
    }

    /**
     * Also by the thread that runs the first job of these.
     *
     * @param index which of the first three threads should do it. If there are not so many, it is the last one. A job that it has not begun yet is forgotten
     */
    public static void aside(final Runnable job, final int index) {
        final AreaThread[] helpers = threads;
        if (helpers.length != 0) {
            final int thread = Math.min(index, helpers.length - 1);
            ASIDE.set(thread, job);
            wake(helpers[thread]);
        }
    }

    @Nullable private static volatile Runnable errand;

    /**
     * Something that has to happen soon but that nobody waits for, and that takes the main thread longer than to wake somebody: the first thread does it, before anything else. Main thread.
     *
     * @return false if nobody can, or if that thread is not done with the last one. Then nothing has happened and the caller does it itself
     */
    public static boolean send(final Runnable job) {
        if (threads.length == 0 || errand != null || Thread.currentThread() != owner) {
            return false;
        }
        errand = job;
        wake(threads[0]);
        return true;
    }

    private static void runErrand() {
        try {
            errand.run(); // only this thread takes it away
        } catch (final Throwable thrown) {
            LOGGER.error("A small job of the server thread has failed", thrown);
        } finally {
            errand = null;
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
        while (isRunning(thread)) {
            try {
                goOn(thread);
            } catch (final Throwable thrown) { // whoever waits for this thread would wait for ever, and nobody would do its errands any more
                LOGGER.error("{} has failed", thread.getName(), thrown);
                OneThread.because("a thread of the tick has failed", null);
                LockSupport.parkNanos(10_000_000L); // if it is something that comes again and again, the log is not all that is left of the server
            }
        }
    }

    private static void goOn(final AreaThread thread) {
        while (isRunning(thread)) {
            if (thread.index == 0 && errand != null) {
                runErrand();
            }
            if (isAsideFor(thread.index + 1) && weft.world.LoaderPass.isOn()) { // not inside of a work that the main thread waits for
                runAside();
            }
            besideOnce(thread);
            final int seen = thread.seen;
            workOnce(thread, seen);
            if (seen == thread.seen) {
                await(thread, seen);
            }
        }
    }

    // a method of its own, so that a parked thread holds no reference to the last work (and through it to a world)
    private static void workOnce(final AreaThread thread, final int seen) {
        final Work work = current;
        if (work == null || !takesPart(thread)) {
            return;
        }
        final int id = work.id;
        if (id != seen) {
            thread.seen = id; // before the work: afterwards the object may already stand for the next one, and one that fails is not tried again
            final long start = Picture.start();
            work.work();
            Picture.end(Picture.Piece.IN, Picture.ON ? kindOf(work) : 0, start);
        }
    }

    // for the same reason
    private static void besideOnce(final AreaThread thread) {
        if (takesPart(thread) && takePieces()) {
            return;
        }
        final Beside work = nextBeside(thread);
        if (work != null) {
            if (work.id - thread.seenBeside > 0) {
                thread.seenBeside = work.id;
            }
            final long start = Picture.start();
            work.work();
            Picture.end(Picture.Piece.IN, Picture.ON ? kindOf(work) : 0, start);
        }
    }

    /** The first one with a piece for this thread. If none has any, one that is new to it and can still get some: there it waits for a while. */
    @Nullable
    private static Beside nextBeside(final AreaThread thread) {
        final Beside[] besides = Crew.besides;
        if (besides.length == 0 || !takesPart(thread) || thread.index + 1 >= teamSize()) { // whoever is one too many would look for a piece again and again and never take it
            return null;
        }
        for (final Beside work : besides) {
            if (work.hasPieces()) {
                return work;
            }
        }
        for (final Beside work : besides) {
            if (work.id - thread.seenBeside > 0 && !work.isClosed()) {
                return work;
            }
        }
        return null;
    }

    private static boolean hasWork(final AreaThread thread, final int seen) {
        final Work work = current;
        if (work != null && work.id != seen && takesPart(thread) || thread.index == 0 && errand != null) {
            return true;
        }
        return nextBeside(thread) != null || hasPieces() && takesPart(thread);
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
            if (isAsideFor(thread.index + 1)) {
                runAside();
            } else if (!waits(thread)) {
                Thread.onSpinWait();
            }
        }
        // first announce, then look again: either this thread sees what changed or the main thread sees the flag
        thread.parked = true;
        if (!hasWork(thread, seen) && (!isHeld(thread) || System.nanoTime() - start >= HELD_NANOS) && isRunning(thread) && !isAsideFor(thread.index + 1)) {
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
        return slot > 0 && slot <= ASIDE.length() && ASIDE.get(slot - 1) != null;
    }

    /** By that thread, also between two pieces of a work: the job begins without an area, as on a thread that has nothing to do, and the work has its area again afterwards. */
    public static void runAside() {
        final Runnable job = ASIDE.getAndSet(slot() - 1, null);
        if (job != null) {
            final long start = Picture.start();
            final Here here = Here.now();
            final TurnState turn = TurnState.now();
            final Area area = here.area;
            final AreaState state = turn.area;
            here.area = null;
            turn.area = null;
            try {
                job.run();
            } finally {
                here.area = area;
                turn.area = state;
            }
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

    /** How many threads are in {@link #doze}. */
    private static final java.util.concurrent.atomic.AtomicInteger DOZING = new java.util.concurrent.atomic.AtomicInteger();

    /** A thread that has found nothing to do for a while in a work that goes on: sleeps until {@link #rouse}, or for this long. */
    static void doze(final AreaThread thread, final java.util.function.BooleanSupplier hasReason, final long nanos) {
        thread.dozes = true;
        DOZING.incrementAndGet();
        if (hasReason.getAsBoolean()) { // first announce, then look again
            LockSupport.parkNanos(thread, nanos);
        }
        thread.dozes = false;
        DOZING.decrementAndGet();
    }

    /** After something was written that those who doze wait for. Any thread. */
    static void rouse() {
        if (DOZING.get() == 0) {
            return;
        }
        for (final AreaThread thread : started) {
            if (thread.dozes) {
                LockSupport.unpark(thread);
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
            if (WOKEN != null) WOKEN.increment();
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
