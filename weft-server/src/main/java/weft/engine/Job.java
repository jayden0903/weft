package weft.engine;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import weft.area.Work;

/**
 * One parallel loop. The counters belong to the loop and not to the pool: a worker that wakes up late holds the old
 * job, finds it used up and leaves. It can never take an item of a newer loop.
 */
final class Job extends Work {

    private static final VarHandle NEXT;
    private static final VarHandle DONE;
    private static final VarHandle BUSY;
    private static final VarHandle FAILURE;

    static {
        try {
            final MethodHandles.Lookup lookup = MethodHandles.lookup();
            NEXT = lookup.findVarHandle(Job.class, "next", int.class);
            DONE = lookup.findVarHandle(Job.class, "done", int.class);
            BUSY = lookup.findVarHandle(Job.class, "busy", long.class);
            FAILURE = lookup.findVarHandle(Job.class, "failure", Throwable.class);
        } catch (final ReflectiveOperationException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    private final RangeTask task;
    private final int size;
    private final int grain;
    private volatile int next;
    private volatile int done;
    private volatile long busy;
    private volatile Throwable failure;

    Job(final RangeTask task, final int size, final int grain) {
        this.task = task;
        this.size = size;
        this.grain = grain;
    }

    /** Takes items until none is left. */
    @Override
    protected void work() {
        for (;;) {
            final int from = (int)NEXT.getAndAdd(this, this.grain);
            if (from >= this.size) {
                return;
            }
            final int to = Math.min(from + this.grain, this.size);
            final long start = System.nanoTime();
            try {
                if (this.failure == null) {
                    this.task.run(from, to);
                }
            } catch (final Throwable thrown) {
                FAILURE.compareAndSet(this, null, thrown);
            } finally {
                BUSY.getAndAdd(this, System.nanoTime() - start);
                weft.Picture.end(weft.Picture.Piece.JOB, from, weft.Picture.start() == 0L ? 0L : start);
                DONE.getAndAdd(this, to - from); // last: publishes everything this thread wrote
            }
        }
    }

    boolean isDone() {
        return this.done == this.size;
    }

    int size() {
        return this.size;
    }

    /** Time spent in the task by all threads together. Only meaningful once {@link #isDone()}. */
    long busy() {
        return this.busy;
    }

    Throwable failure() {
        return this.failure;
    }
}
