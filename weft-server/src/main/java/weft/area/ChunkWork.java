package weft.area;

import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkTaskScheduler;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.NewChunkHolder;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.task.ChunkFullTask;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;
import weft.MainEpoch;
import weft.Switch;
import weft.Timings;
import weft.lane.Lane;
import weft.lane.LongWaits;
import weft.world.ChunkPreview;

/**
 * What the chunk system has for the server thread, done while the areas run: tickets that have come or gone, chunks that get another status because of it, and chunks that have been loaded.
 *
 * <p>Paper does the first two before the levels tick, and all of it between two turns of anybody ({@code executeMidTickTasks}), wherever the chunk is. Here it is a turn of the server thread between two
 * areas: those that have land near the chunk come to rest for it, one or two of a hundred, and all others go on. Entities that come with it have their first turn in the next tick.</p>
 *
 * <p><b>In the same order with any number of threads.</b> Which chunks tick decides what an area does. So those that have to change when the areas are about to run change before the areas around them
 * begin ({@link #hold}, {@link #first}), and what the areas themselves cause, by the way of their players, has its turn when all of them are done ({@link #rest}). Only a chunk that comes from the disk
 * or the generator comes in the middle of a tick, as in Paper: nobody can say when it is there.</p>
 *
 * <p>Code of plugins runs in it, for the events of a chunk. That is a lane turn like any other: whatever it touches comes to rest first. Tasks of which nobody knows what they do wait until the areas
 * are done.</p>
 */
public final class ChunkWork {

    private static final Switch SWITCH = Switch.of("areas.chunks", true);
    /** Off: a chunk changes its status whenever the server thread has time, also in the middle of the tick of its area. */
    private static final Switch ORDERED = Switch.of("areas.chunks.ordered", true);
    /** For loaded chunks in one tick, in nanoseconds. Paper takes a part of the tick for them, too. What is left has its turn after the areas, or between two ticks. */
    private static final long MOST_NANOS = Long.getLong("weft.areas.chunksMicros", 1_000L) * 1_000L;
    /** Off: the areas around a chunk that has been loaded are waited for as long as it takes, and each chunk has a stop of its own. */
    private static final Switch BOUNDED = Switch.of("areas.chunks.bounded", true);
    /** So long the areas around a chunk rest for those that come after it, in nanoseconds: most of them are for the same player, so for the same areas. */
    private static final long STOP_NANOS = 300_000L;
    /** What a chunk that comes or goes writes lies within so many chunks: {@link weft.spawn.SpawnReach} looks that far, everything else less. */
    private static final int AROUND = 8;

    // Main thread only
    private static final ArrayDeque<Runnable> LATER = new ArrayDeque<>();
    /** The next task of the chunk system that begins is one of {@link #one}. */
    private static boolean takes;
    /** So long it may wait for the areas around its chunk. If they do not come to rest in time it has its turn when all of them are done. 0: as long as it takes. */
    private static long patience;
    /** Chunks that have to change their status only are noted, {@link #one} does it for one after the other. */
    private static boolean notes;

    private final List<ServerLevel> levels;
    private final boolean ordered = ORDERED.on();
    private long left = MOST_NANOS;

    /** For one tick. */
    ChunkWork(final List<ServerLevel> levels) {
        this.levels = levels;
    }

    /** Main thread at the front: whether this tick does it beside the areas. */
    static boolean isOn(final ServerLevel level) {
        return SWITCH.on() && level.weft$areas.isDivided();
    }

    /** The levels of these for which it is on. */
    static List<ServerLevel> of(final List<ServerLevel> levels) {
        final List<ServerLevel> on = new ArrayList<>(levels.size());
        for (final ServerLevel level : levels) {
            if (isOn(level)) {
                on.add(level);
            }
        }
        return on;
    }

    /** Main thread while areas run, between two of its own. */
    boolean isWaiting() {
        for (int i = 0; i < this.levels.size(); ++i) {
            final ChunkTaskScheduler scheduler = this.levels.get(i).moonrise$getChunkTaskScheduler();
            if (!this.ordered && scheduler.chunkHolderManager.weft$hasTicketUpdates() || this.left > 0L && scheduler.weft$hasMainThreadTasks()) {
                return true;
            }
        }
        return false;
    }

    /** Main thread while areas run, between two of its own: what there is, and what areas call for in between. */
    void run() {
        if (!this.isWaiting()) {
            return;
        }
        final long start = System.nanoTime();
        LongWaits.part("loaded chunks");
        for (int i = 0; i < this.levels.size(); ++i) {
            while (this.one(this.levels.get(i))) {
                Lane.serve();
            }
        }
        LongWaits.part(null);
        Timings.end(Timings.Phase.CHUNK_BESIDE, start);
    }

    /**
     * Main thread, before other threads may take an area: those around the chunks that have to change their status rest until {@link #first} is over, however many threads there are.
     */
    void hold() {
        if (!this.ordered) {
            return;
        }
        for (int i = 0; i < this.levels.size(); ++i) {
            final ServerLevel level = this.levels.get(i);
            final ChunkHolderManager holders = level.moonrise$getChunkTaskScheduler().chunkHolderManager;
            if (holders.weft$hasTicketUpdates()) {
                holders.weft$processTicketUpdates(false);
                holders.weft$forFullUpdates(holder -> reach(level, holder.chunkX, holder.chunkZ));
            }
        }
        Lane.hold();
    }

    /** Main thread, when the others have begun with the other areas: these chunks, and then the areas around them go on. */
    void first() {
        if (!this.ordered) {
            return;
        }
        final long start = System.nanoTime();
        LongWaits.part("chunks with another status");
        try {
            for (int i = 0; i < this.levels.size(); ++i) {
                final ChunkHolderManager holders = this.levels.get(i).moonrise$getChunkTaskScheduler().chunkHolderManager;
                for (NewChunkHolder next; (next = holders.weft$nextFullUpdate()) != null; ) { // not the tickets again: the areas that run have new ones already
                    final NewChunkHolder holder = next;
                    turn(() -> holders.weft$fullUpdate(holder));
                    Lane.serve();
                }
            }
        } finally {
            Lane.letGo();
            LongWaits.part(null);
            Timings.end(Timings.Phase.CHUNK_BESIDE, start);
        }
    }

    /** Main thread, when all areas are done: what they have caused. */
    void rest() {
        if (!this.ordered) {
            return;
        }
        final long start = System.nanoTime();
        for (int i = 0; i < this.levels.size(); ++i) {
            final ChunkHolderManager holders = this.levels.get(i).moonrise$getChunkTaskScheduler().chunkHolderManager;
            while (holders.weft$hasTicketUpdates()) {
                holders.weft$processTicketUpdates(false);
                for (NewChunkHolder next; (next = holders.weft$nextFullUpdate()) != null; ) {
                    final NewChunkHolder holder = next;
                    turn(() -> holders.weft$fullUpdate(holder));
                }
            }
        }
        final long until = System.nanoTime() + MOST_NANOS;
        while (!LATER.isEmpty() && System.nanoTime() - until < 0L) { // also if there is no time between two ticks
            turn(ChunkWork::runLater);
        }
        Timings.end(Timings.Phase.CHUNK_BESIDE, start);
    }

    private boolean one(final ServerLevel level) {
        final ChunkTaskScheduler scheduler = level.moonrise$getChunkTaskScheduler();
        final ChunkHolderManager holders = scheduler.chunkHolderManager;
        if (!this.ordered && holders.weft$hasTicketUpdates()) {
            holders.weft$processTicketUpdates(false); // under the locks of the chunk system, as the areas do it for their players
            final NewChunkHolder holder = holders.weft$nextFullUpdate();
            if (holder != null) {
                turn(() -> holders.weft$fullUpdate(holder));
            }
            return true;
        }
        if (this.left <= 0L || !scheduler.weft$hasMainThreadTasks()) {
            return false;
        }
        final long start = System.nanoTime();
        final boolean[] ran = new boolean[1];
        takes = true;
        patience = BOUNDED.on() ? this.left : 0L;
        try {
            turn(() -> {
                ran[0] = scheduler.executeMainThreadTask();
                for (long since; ran[0] && patience > 0L && (since = System.nanoTime() - start) < STOP_NANOS && since < this.left && scheduler.weft$hasMainThreadTasks() && !Lane.isCalled(); ) {
                    patience = this.left - since;
                    takes = true;
                    MainEpoch.changed();
                    if (!scheduler.executeMainThreadTask()) {
                        break;
                    }
                }
            });
        } finally {
            takes = false;
            this.left -= System.nanoTime() - start;
        }
        return ran[0]; // the queue also counts one that another thread is just about to put into it
    }

    private static void turn(final Runnable task) {
        ChunkPreview.pauseReaders(); // as in ServerChunkCache.MainThreadExecutor.pollTask
        MainEpoch.changed();
        try {
            Lane.own(task);
        } finally {
            MainEpoch.changed();
        }
    }

    // ---- hooks in the chunk system

    /** For {@code ChunkTaskScheduler}, by any thread: a task that goes into the queue of the server thread. */
    public static Runnable task(final ServerLevel level, final int chunkX, final int chunkZ, final Runnable task) {
        return Areas.ENABLED && !(task instanceof Note) ? new Task(level, chunkX, chunkZ, Trace.named(task), task instanceof ChunkFullTask) : Trace.named(task);
    }

    /** @param known a chunk that has been loaded: only then somebody knows what it does */
    private record Task(ServerLevel level, int chunkX, int chunkZ, Runnable task, boolean known) implements Runnable {

        @Override
        public void run() {
            if (takes) {
                takes = false; // if it waits for a chunk, other tasks run meanwhile
                if (!this.known || patience > 0L && !reachWithin(this.level, this.chunkX, this.chunkZ, patience)) {
                    LATER.add(this.known ? this::later : this.task);
                    return;
                }
                if (patience == 0L) {
                    reach(this.level, this.chunkX, this.chunkZ);
                }
            }
            this.task.run();
        }

        /** When all areas are done nobody has to be waited for. But the server thread also comes here while it waits for a chunk of another level, and there only that level rests. */
        private void later() {
            reach(this.level, this.chunkX, this.chunkZ);
            this.task.run();
        }
    }

    /** Chunks that have to change their status, from another thread. */
    public record Note(Runnable task) implements Runnable {

        @Override
        public void run() {
            final boolean before = notes;
            notes = takes;
            takes = false;
            try {
                this.task.run();
            } finally {
                notes = before;
            }
        }
    }

    /** Whether chunks that have to change their status wait for {@link #one}. */
    public static boolean onlyNotes() {
        return notes;
    }

    /** Before a chunk gets another status or comes into the level. Nothing if no area runs. */
    public static void reach(final ServerLevel level, final int chunkX, final int chunkZ) {
        if (Areas.isAsking()) {
            Lane.reach(waiting(level));
            Lane.reach(level, new AABB(chunkX - AROUND << 4, 0.0, chunkZ - AROUND << 4, (chunkX + AROUND + 1 << 4) - 1, 0.0, (chunkZ + AROUND + 1 << 4) - 1));
        }
    }

    private static boolean reachWithin(final ServerLevel level, final int chunkX, final int chunkZ, final long nanos) {
        final long until = System.nanoTime() + nanos;
        final Area waiting = Areas.isAsking() ? waiting(level) : null;
        return (waiting == null || Lane.reachWithin(List.of(waiting), nanos))
            && Lane.reachWithin(level, chunkX - AROUND, chunkZ - AROUND, chunkX + AROUND, chunkZ + AROUND, Math.max(0L, until - System.nanoTime()));
    }

    /** Players who are where no land is yet, for example because they have just joined, have an area without land. This chunk may be the one they wait for, and then it writes them. Null if there is nobody. */
    @Nullable
    private static Area waiting(final ServerLevel level) {
        final Area nowhere = level.weft$areas.isDivided() ? level.weft$areas.nowhere() : null;
        return nowhere == null || nowhere.players().isEmpty() ? null : nowhere;
    }

    /** Server thread, before it looks for a task of the chunk system: one of those that had to wait for the areas. */
    public static boolean runLater() {
        final Runnable task = LATER.isEmpty() || takes ? null : LATER.poll();
        if (task != null) {
            task.run();
        }
        return task != null;
    }

    public static boolean hasLater() {
        return !LATER.isEmpty();
    }
}
