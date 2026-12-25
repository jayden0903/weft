package weft.area;

import com.mojang.logging.LogUtils;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import javax.annotation.Nullable;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;
import weft.Counts;
import weft.Switch;
import weft.Timings;
import weft.lane.Lane;

/**
 * The ticks of all areas. Everybody takes the next one until none is left, the dearest first.
 *
 * <p>Nobody can say beforehand what an area costs, some last twice as long as in the tick before. So the threads would be done at different times, and wait. What can be cut into small pieces
 * comes at the end therefore and fills that up: the <b>second half</b> of each area, which is what Paper does when all levels are done, the connections of its players ({@link AreaRun#second}), and then
 * packets that have come for them meanwhile ({@link PacketRound#drain}).</p>
 */
final class AreaWork extends Work {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Off: whoever runs an area does its second half at once. */
    private static final Switch LATER = Switch.of("areas.later", true);
    /** With fewer threads than that there is little to fill up. */
    private static final int LATER_FROM = Integer.getInteger("weft.areas.laterFrom", 3);

    /** Off: a thread that finds nothing stays awake until the last area is done, however long that takes. */
    private static final Switch DOZE = Switch.of("areas.doze", true);
    /** Off: whoever has nothing left stays awake while the server thread runs an area of its own. */
    private static final Switch REST = Switch.of("areas.rest", true);
    /** So long a thread looks for something to do before it sleeps. Whoever opens a second half and whoever is the last one wakes it; for packets it looks again after a while. */
    private static final long AWAKE_NANOS = 300_000L;
    private static final long LOOK_NANOS = 1_000_000L;

    /** The first half is over, and whoever comes may do the second one. */
    private static final int OPEN = 1;
    /** Somebody has it. */
    private static final int TAKEN = 2;
    /** Its tick is over. */
    private static final int DONE = 3;

    final Area[] areas;
    /** For the main thread alone, see {@link Allot}. */
    private final Area[] loud;
    private final AtomicInteger next = new AtomicInteger();
    /** How many are {@link #DONE}, or were it before somebody looked for packets there. */
    private final AtomicInteger done = new AtomicInteger();
    private final AtomicInteger open = new AtomicInteger();
    private final AtomicIntegerArray states;
    /** So many threads look for a second half or for packets. */
    private final AtomicInteger looking = new AtomicInteger();
    /** The main thread takes all of them. */
    private final boolean alone;
    private final boolean later;
    private final boolean early;
    /** The main thread unloads chunks in them before it takes areas. */
    private final List<ServerLevel> levels;
    private final ChunkWork chunks;
    @Nullable
    private volatile Throwable thrown;
    @Nullable
    private ServerLevel where;

    AreaWork(final Area[] areas, final Area[] loud, final List<ServerLevel> levels, final ChunkWork chunks, final boolean alone) {
        this.areas = areas;
        this.loud = loud;
        this.states = new AtomicIntegerArray(areas.length);
        this.alone = alone;
        this.later = !alone && Crew.parallelism() >= LATER_FROM && LATER.on();
        this.early = !alone && Crew.parallelism() > 1 && PacketRound.isEarly();
        this.levels = levels;
        this.chunks = chunks;
    }

    /** Main thread. Returns when all are done. */
    void run() {
        this.chunks(this.chunks::hold);
        if (Crew.parallelism() == 1 || this.areas.length == 0 || this.alone) {
            this.chunks(this.chunks::first);
            this.chunks();
            this.runLoud();
            this.work();
            return;
        }
        Crew.publish(this, this.loud.length == 0 ? this.areas.length - 1 : this.areas.length);
        if (this.loud.length != 0 && REST.on()) {
            Crew.holdFor(AWAKE_NANOS); // when the others are done with theirs, the server thread is not: then they sleep instead of looking for more
        }
        try {
            this.chunks(this.chunks::first);
            this.chunks();
            for (final ServerLevel level : this.levels) {
                this.beside(level);
            }
            this.runLoud();
            this.work();
        } catch (final Throwable thrown) {
            this.failed(thrown);
        }
        final long start = Timings.start();
        while (!this.isDone()) { // whatever happens here, nobody may go on while an area runs: after an exception everything is saved
            try {
                Lane.serveUntil(() -> this.isDone() || this.open.get() > 0 || this.chunks.isWaiting());
                this.work(); // a thread can have gone to sleep and left a second half, and after an exception there are still areas
            } catch (final Throwable thrown) {
                this.failed(thrown);
            }
        }
        Timings.end(Timings.Phase.PARALLEL_WAIT, start);
        Crew.withdraw();
    }

    /** Both halves at once. Its packets wait for the end of the tick: this thread handles them there as well, and in the order of the queue. */
    private void runLoud() {
        for (final Area area : this.loud) {
            Lane.serve();
            this.chunks();
            try {
                AreaRun.run(Here.now(), area, false, false);
            } catch (final Throwable thrown) {
                this.failed(area.level, thrown, area);
            }
        }
    }

    /** Main thread, when all areas of this tick are done, the crowded ones too: what they have caused in the chunk system. */
    void rest() {
        this.chunks.rest();
    }

    private void chunks() {
        this.chunks(this.chunks::run);
    }

    private void chunks(final Runnable task) {
        try {
            task.run();
        } catch (final Throwable thrown) {
            this.failed(MinecraftServer.getServer().overworld(), thrown, "the chunk system");
        }
    }

    private void beside(final ServerLevel level) {
        try {
            level.getChunkSource().weft$unloadBeside();
        } catch (final Throwable thrown) {
            this.failed(level, thrown, level);
        } finally {
            Lane.over();
        }
    }

    /** The server thread, in no area. */
    private void failed(final Throwable thrown) {
        this.failed(MinecraftServer.getServer().overworld(), thrown, "what the server thread does beside the areas");
    }

    private synchronized void failed(final ServerLevel level, final Throwable thrown, final Object at) {
        if (this.thrown == null) {
            this.where = level;
            this.thrown = thrown;
        } else {
            LOGGER.error("One more exception, in {}", at, thrown);
        }
    }

    void rethrow() {
        if (this.thrown != null && !OneThread.takes(this.thrown)) {
            throw AreaRun.crash(this.where, this.thrown);
        }
    }

    private boolean isDone() {
        return !this.areTicking() && this.looking.get() == 0;
    }

    private boolean areTicking() {
        return this.done.get() < this.areas.length;
    }

    @Override
    protected void work() {
        final Here here = Here.now();
        while (!here.ofAreaThread || Crew.mayGoOn((AreaThread)here.thread)) {
            if (!here.ofAreaThread) {
                Lane.serve();
                this.chunks();
            }
            final int index = this.next.get() < this.areas.length ? this.next.getAndIncrement() : this.areas.length;
            if (index >= this.areas.length) {
                this.look(here);
                return;
            }
            final Area area = this.areas[index];
            boolean opens = false;
            try {
                opens = AreaRun.run(here, area, this.later, this.early);
            } catch (final Throwable thrown) {
                this.failed(area.level, thrown, area);
            } finally {
                if (opens) {
                    this.open.incrementAndGet();
                    this.states.set(index, OPEN);
                    Crew.rouse();
                    Lane.wakeMain();
                } else {
                    this.finished(index);
                }
            }
        }
    }

    private void finished(final int index) {
        this.states.set(index, DONE);
        if (this.done.incrementAndGet() == this.areas.length) {
            Crew.rouse();
            Lane.wakeMain();
        }
    }

    /**
     * No area is left. Until all are done: second halves, first of those that this thread has run itself, and packets for the players of areas that are done, one at a time, so that nobody has to wait
     * for more than that. The main thread returns when it finds nothing, there may be calls for it.
     */
    private void look(final Here here) {
        this.looking.incrementAndGet(); // from here on the main thread waits for this one, if there is still an area that runs
        try {
            final int slot = Crew.slot();
            boolean own = true;
            long since = 0L; // when it has begun to find nothing
            while (this.areTicking() && (!here.ofAreaThread || Crew.mayGoOn((AreaThread)here.thread))) {
                boolean found = false;
                for (int i = 0; i < this.areas.length && this.areTicking(); ++i) {
                    final int state = this.states.get(i);
                    if (state == OPEN && (!own || this.areas[i].ranOn == slot) && this.states.compareAndSet(i, OPEN, TAKEN)) {
                        this.open.decrementAndGet();
                        this.second(here, i);
                        found = true;
                        if (!here.ofAreaThread) {
                            Lane.serve();
                        }
                    } else if (state == DONE && !own && this.early && here.ofAreaThread && PacketRound.isWaiting(this.areas[i]) && this.states.compareAndSet(i, DONE, TAKEN)) {
                        this.packets(here, i);
                    }
                }
                if (own) {
                    own = false;
                } else if (found) {
                    since = 0L;
                } else {
                    if (!here.ofAreaThread || !Crew.haveOwnCores()) {
                        return;
                    }
                    final long now = System.nanoTime();
                    if (since == 0L) {
                        since = now;
                    }
                    if (now - since > AWAKE_NANOS && DOZE.on()) { // somebody has a long turn, perhaps because he waits for a thread that this one keeps from its core
                        Crew.doze((AreaThread)here.thread, () -> this.areTicking() && this.open.get() == 0, LOOK_NANOS);
                    }
                    for (int i = 0; i < 50 && this.areTicking(); ++i) {
                        Thread.onSpinWait();
                    }
                }
            }
        } finally {
            if (this.looking.decrementAndGet() == 0) {
                Lane.wakeMain();
            }
        }
    }

    private void second(final Here here, final int index) {
        final Area area = this.areas[index];
        try {
            AreaRun.second(here, area, this.early);
        } catch (final Throwable thrown) {
            this.failed(area.level, thrown, area);
        } finally {
            this.finished(index);
        }
    }

    private void packets(final Here here, final int index) {
        final Area area = this.areas[index];
        try {
            AreaRun.again(here, area, () -> {
                PacketRound.drain(here, area, this::areTicking);
                Counts.mark(Timings.Phase.AREA_PACKETS);
            });
        } catch (final Throwable thrown) {
            this.failed(area.level, thrown, area);
        } finally {
            this.states.set(index, DONE);
        }
    }

    // ---- to look at

    long nanos() {
        long sum = 0L;
        for (final Area area : this.areas) {
            sum += area.cost;
        }
        for (final Area area : this.loud) {
            sum += area.cost;
        }
        return sum;
    }

    long longest() {
        long most = 0L;
        for (final Area area : this.areas) {
            most = Math.max(most, area.cost);
        }
        for (final Area area : this.loud) {
            most = Math.max(most, area.cost);
        }
        return most;
    }
}
