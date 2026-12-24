package weft.engine;

import java.util.concurrent.atomic.AtomicIntegerArray;
import weft.Timings;
import weft.area.AreaThread;
import weft.area.Crew;
import weft.area.Work;

/**
 * A loop that runs ahead of the main thread. The main thread does not wait for its end as in {@link WeftEngine#parallelFor}: it uses the results
 * of one item after the other, helps while the next one is not ready, and does its own work in between.
 *
 * <p>The items only read the world, and it does not change while they do: before the main thread writes something that they may read, it calls
 * {@link #pause}, which returns when no worker reads any more. {@link #resume} lets them go on. So an item asks {@link #mayGoOn}
 * every few microseconds, and does not hold on to anything that it has read before.</p>
 *
 * <p>All methods but {@link #run} and {@link #mayGoOn} are for the main thread.</p>
 */
public abstract class AheadLoop {

    private static final int RUNNING = 0;
    private static final int PAUSED = 1;
    private static final int ENDED = 2;

    private final Feature feature;
    private Run run; // null if there is none
    private boolean paused;
    private long started;
    private long waited;

    protected AheadLoop(final Feature feature) {
        this.feature = feature;
    }

    /** Finds out something about an item without changing the world. The slot is another number for each thread, see {@link WeftEngine#slot}. */
    protected abstract void run(int item, int slot);

    /** Between two steps of an item. False if the loop is over: then the item returns at once and touches nothing. */
    protected final boolean mayGoOn(final int slot) {
        if (slot == 0) {
            return true; // the main thread
        }
        final Run run = this.run;
        return run.state == RUNNING || run.leaveAndEnter(Crew.threads()[slot - 1].loop);
    }

    /**
     * For an item that finds out that the main thread will probably end the loop when it gets there. No later item is begun before the main thread
     * asks for one: the work would be lost.
     */
    protected final void expectEndAt(final int item) {
        final Run run = this.run;
        if (item < run.last) { // two threads may do that at once, then the wrong one may win, which costs only work
            run.last = item;
        }
    }

    /** Lets the workers begin with the items 0 to {@code size} - 1, in this order. False if there are no workers or if another loop is running. */
    protected final boolean start(final int size) {
        if (this.run != null) {
            throw new IllegalStateException();
        }
        if (this.feature.isTripped()) {
            return false;
        }
        this.started = System.nanoTime();
        this.waited = 0L;
        this.paused = false;
        this.run = new Run(this, size);
        if (!WeftEngine.publish(this.run, size)) {
            this.run = null;
            return false;
        }
        return true;
    }

    protected final boolean isRunning() {
        return this.run != null;
    }

    /** Returns when the item is done. False if some item failed: then no result may be used any more. */
    protected final boolean await(final int item) {
        final Run run = this.run;
        if (run.done.getAcquire(item) != 0) {
            return true;
        }
        this.resume();
        while (run.done.getAcquire(item) == 0) {
            if (run.failure != null) {
                return false;
            }
            if (item > run.last) {
                run.last = Integer.MAX_VALUE;
            }
            if (run.mayTake()) {
                final int next = run.take();
                if (next < run.size) {
                    WeftEngine.runOnMain(run, next);
                }
                continue;
            }
            final long start = System.nanoTime();
            while (run.done.getAcquire(item) == 0 && run.failure == null && item <= run.last) {
                Thread.onSpinWait();
            }
            this.waited += System.nanoTime() - start;
            weft.Picture.end(weft.Picture.Piece.LAST, 4, weft.Picture.start() == 0L ? 0L : start);
        }
        return true;
    }

    /** When this returns, no worker reads the world until {@link #resume}. */
    protected final void pause() {
        if (this.run != null && !this.paused) {
            this.paused = true;
            this.run.state = PAUSED;
            this.awaitReaders();
        }
    }

    protected final void resume() {
        if (this.paused) {
            this.paused = false;
            this.run.state = RUNNING;
        }
    }

    /** When this returns, no worker does anything for this loop any more. */
    protected final void end() {
        final Run run = this.run;
        if (run == null) {
            return;
        }
        run.state = ENDED;
        this.awaitReaders();
        this.run = null;
        this.paused = false;
        Crew.withdraw();
        final long end = System.nanoTime();
        Timings.end(Timings.Phase.PARALLEL_WAIT, end - this.waited);
        this.feature.record(run.size, run.busyOnMain + WeftEngine.takeBusy(), end - this.started, this.waited);
        if (run.failure != null) {
            this.feature.trip(run.failure);
        }
    }

    private void awaitReaders() {
        final long start = System.nanoTime();
        WeftEngine.awaitReaders();
        this.waited += System.nanoTime() - start;
    }

    /** One start of a loop. As a {@link Job}, it belongs to the loop: a worker that comes late finds it ended. */
    static final class Run extends Work {

        private static final int LINE = 32; // more than a cache line of ints

        private final AheadLoop loop;
        private final int size;
        private final AtomicIntegerArray next = new AtomicIntegerArray(2 * LINE + 1); // alone in its cache line, because each take makes the others wait
        private final AtomicIntegerArray done;
        private volatile int state;
        private volatile int last = Integer.MAX_VALUE; // no item after this one is begun for now
        private volatile Throwable failure;
        private long busyOnMain;

        Run(final AheadLoop loop, final int size) {
            this.loop = loop;
            this.size = size;
            this.done = new AtomicIntegerArray(size);
        }

        private boolean mayTake() {
            final int next = this.next.get(LINE);
            return next < this.size && next <= this.last;
        }

        private int take() {
            return this.next.getAndIncrement(LINE);
        }

        @Override
        protected void work() {
            final AreaThread thread = (AreaThread)Thread.currentThread();
            final LoopState worker = thread.loop;
            for (;;) {
                while (!this.mayTake()) {
                    if (this.next.get(LINE) >= this.size || this.state == ENDED) {
                        return;
                    }
                    Thread.onSpinWait();
                }
                final int item = this.take();
                if (item >= this.size || !this.enter(worker)) {
                    return;
                }
                final long start = System.nanoTime();
                worker.paused = 0L;
                this.runItem(item, thread.index + 1);
                if (!worker.reading) {
                    return; // the loop ended meanwhile
                }
                worker.busy += System.nanoTime() - start - worker.paused;
                worker.reading = false;
            }
        }

        void runOnMain(final int item) {
            final long start = System.nanoTime();
            this.runItem(item, 0);
            this.busyOnMain += System.nanoTime() - start;
        }

        private void runItem(final int item, final int slot) {
            final long start = weft.Picture.start();
            try {
                this.loop.run(item, slot);
                this.done.setRelease(item, 1); // publishes the result. Nobody asks for it if the loop is over
            } catch (final Throwable thrown) {
                this.failure = thrown;
            }
            weft.Picture.end(weft.Picture.Piece.AHEAD, item, start);
        }

        /**
         * First announce, then look: either this thread sees that the main thread wants to write, or the main thread sees that this one reads.
         *
         * @return false if the loop is over
         */
        private boolean enter(final LoopState worker) {
            for (;;) {
                worker.reading = true;
                int state = this.state;
                if (state == RUNNING) {
                    return true;
                }
                worker.reading = false;
                final long start = System.nanoTime();
                while (state == PAUSED) {
                    Thread.onSpinWait();
                    state = this.state;
                }
                worker.paused += System.nanoTime() - start;
                if (state == ENDED) {
                    return false;
                }
            }
        }

        private boolean leaveAndEnter(final LoopState worker) {
            worker.reading = false;
            return this.enter(worker);
        }
    }
}
