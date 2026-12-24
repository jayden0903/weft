package weft.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import weft.Switch;
import weft.Timings;
import weft.area.AreaThread;
import weft.area.Crew;
import weft.area.Here;

/**
 * Parallel loops inside the server tick. {@link #parallelFor} splits a loop between the main thread and a few workers, the
 * {@link Crew}, and returns when every item is done. Meanwhile the main thread does nothing else, so the world does not change.
 *
 * <p>Opening a loop costs 10 to 20 us. Do not open one for less than 100 us of work, and choose the grain so that one
 * piece takes 20 to 50 us: a worker that the system pauses holds up the tick by at most one piece.</p>
 *
 * <p>{@code -Dweft.engine=true} starts the workers. Without it nothing here runs. A worker is an {@link AreaThread} without an area: all thread checks of the server and of
 * Bukkit refuse it.</p>
 */
public final class WeftEngine {

    public static final Switch SWITCH = Switch.of("engine", false);

    private static final long STUCK_NANOS = 5_000_000_000L;

    // written by the main thread only
    private static boolean looping;

    private WeftEngine() {
    }

    /**
     * Whether the calling thread is working on a loop, as a worker or as the main thread, which takes its share of the
     * items. Server code that would write, or wait for the main thread, asks this first and throws
     * {@link WeftAbort#INSTANCE}. Other threads always get false. Costs nothing while the engine is off.
     */
    public static boolean inLoop() {
        if (!SWITCH.enabled()) {
            return false;
        }
        if (Crew.isOwner()) {
            return looping;
        }
        final Here here = Here.orNull();
        return here != null && !here.isTicking();
    }

    /** Runs something on the main thread as if it belonged to a loop: whatever would write throws {@link WeftAbort}. For the verify mode. */
    public static boolean dryRun(final BooleanSupplier task) {
        if (looping || !Crew.isOwner()) {
            throw new IllegalStateException();
        }
        looping = true;
        try {
            return task.getAsBoolean();
        } finally {
            looping = false;
        }
    }

    /**
     * Runs {@code task} for all items from 0 to {@code size}, in pieces of {@code grain}.
     *
     * @return false if the loop did not run or failed. Then no result may be used and the caller runs the original code
     */
    public static boolean parallelFor(final Feature feature, final int size, final int grain, final RangeTask task) {
        if (Crew.parallelism() == 1 || size <= grain || looping || Crew.isBusy() || feature.isTripped() || !Crew.isOwner()) {
            return false;
        }
        final long start = System.nanoTime();
        final Job job = new Job(task, size, grain);
        final long workDone;
        looping = true;
        try {
            Crew.publish(job, (size - 1) / grain);
            job.work();
            workDone = System.nanoTime();
            awaitWorkers(job, workDone);
            weft.Picture.end(weft.Picture.Piece.LAST, 6, weft.Picture.start() == 0L ? 0L : workDone);
        } finally {
            Crew.withdraw();
            looping = false;
        }
        final long end = System.nanoTime();
        Timings.end(Timings.Phase.PARALLEL_WAIT, workDone);
        feature.record(job.size(), job.busy(), end - start, end - workDone);
        if (job.failure() != null) {
            feature.trip(job.failure());
            return false;
        }
        return true;
    }

    // ---- for AheadLoop

    static boolean publish(final AheadLoop.Run run, final int size) {
        if (Crew.parallelism() == 1 || size == 0 || looping || Crew.isBusy() || !Crew.isOwner()) {
            return false;
        }
        Crew.publish(run, size);
        return true;
    }

    static void runOnMain(final AheadLoop.Run run, final int item) {
        looping = true;
        try {
            run.runOnMain(item);
        } finally {
            looping = false;
        }
    }

    static void awaitReaders() {
        for (final AreaThread thread : Crew.threads()) {
            while (thread.loop.reading) {
                Thread.onSpinWait();
            }
        }
    }

    /** The time that the workers have worked for the loop that has just ended. */
    static long takeBusy() {
        long busy = 0L;
        for (final AreaThread thread : Crew.threads()) {
            busy += thread.loop.busy;
            thread.loop.busy = 0L;
        }
        return busy;
    }

    // It never gives up: a worker could still be writing its results.
    private static void awaitWorkers(final Job job, final long start) {
        boolean reported = false;
        while (!job.isDone()) {
            for (int i = 0; i < 1000 && !job.isDone(); ++i) {
                Thread.onSpinWait();
            }
            if (!reported && System.nanoTime() - start > STUCK_NANOS) {
                reported = true;
                Crew.log("Waiting for Weft workers for more than 5 s");
            }
        }
    }

    /** One line for the threads and one per feature. */
    public static List<String> describe() {
        final List<String> lines = new ArrayList<>();
        final int count = Crew.parallelism() - 1;
        lines.add(count == 0 ? "engine: off" : "engine: " + count + " threads and the main thread");
        for (final Feature feature : Feature.all()) {
            lines.add(feature.describe());
        }
        return lines;
    }
}
