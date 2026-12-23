package weft.area;

import ca.spottedleaf.moonrise.common.util.TickThread;
import javax.annotation.Nullable;
import weft.turn.Turn;

/**
 * Where the calling thread is: in which area, in whose turn, and what it has for itself there. Every {@link TickThread} has one, in the final
 * field {@code weft$here}: never null, one read. Only its own thread touches it, with one exception: while an area thread
 * stands at a {@link weft.lane.Lane#call call}, the main thread reads it.
 *
 * <p><b>During a lane turn</b> the main thread has the {@link #area} and the {@link #turn} of the thread that called. So whatever a listener does goes on
 * in the turn of the entity that caused the event: same area, same random numbers, same captured blocks. Afterwards it has its own back.</p>
 *
 * <p><b>What belongs here and what into {@link Turn}:</b> what a single entity, container or player turn has begun and a listener has to find
 * again goes into {@code Turn}, because that object is handed over: random numbers now; captured blocks, the neighbour updater and drops
 * when they leave {@code Level} (package E). What is only a buffer, and empty whenever a listener can run, goes here.</p>
 */
public final class Here {

    /** Whose this is. */
    public final TickThread thread;
    /** False for the server thread. */
    public final boolean ofAreaThread;

    /**
     * The area whose work this thread does, or that called for this lane turn. Null on the main thread between areas, at the front and at the end of a
     * tick and between ticks: then nothing is its own, and it {@link weft.lane.Lane#reach reaches} whatever it touches while areas run. Null on an
     * {@link AreaThread} that has no area: then it is no tick thread, and may only read, for one of the loops of {@link weft.engine.WeftEngine}.
     */
    @Nullable
    public Area area;

    /** Never null. {@link Turn#entity} is null between two turns. The object is reused: do not keep it. */
    public Turn turn = new Turn();

    /** How many locks this thread holds, see {@link weft.lane.Locks}. Has to be 0 at a call. */
    public int locks;

    /** See {@link weft.ai.BrainPlan#started}. */
    public boolean startsBehaviours;

    public Here(final TickThread thread) {
        this.thread = thread;
        this.ofAreaThread = thread instanceof AreaThread;
    }

    /** Of the calling thread, which has to be a tick thread or an area thread. */
    public static Here now() {
        return ((TickThread)Thread.currentThread()).weft$here;
    }

    /** Of the calling thread, or null: chunk workers, network threads and threads of plugins have none. */
    @Nullable
    public static Here orNull() {
        return Thread.currentThread() instanceof final TickThread thread ? thread.weft$here : null;
    }

    /** By thread. Not the opposite of "is the server thread": there are other threads as well. */
    public static boolean onAreaThread() {
        return Thread.currentThread() instanceof AreaThread;
    }

    /** Whether the server's own checks let this thread write: the server thread always, an area thread while it has an area. */
    public boolean isTicking() {
        return !this.ofAreaThread || this.area != null;
    }

    /** From now on this thread does the work of the area. Waits while the main thread wants the area at rest. */
    public void enter(final Area area) {
        if (this.area != null) {
            throw new IllegalStateException(this + " is still in " + this.area);
        }
        if (this.ofAreaThread && !Areas.isAsking()) {
            throw new IllegalStateException("The gates are asleep, see Areas.begin(parallel)");
        }
        if (this.ofAreaThread && area.level != null && !weft.state.Shared.isShared()) {
            throw new IllegalStateException("The tables of " + area.level + " are only good for one thread, see Shared.begin(levels)");
        }
        area.begin(this);
        this.area = area;
    }

    /** The end of {@link #enter}. The area is at rest again. */
    public void leave() {
        final Area area = this.area;
        this.area = null;
        area.end();
    }

    @Override
    public String toString() {
        return this.thread.getName();
    }
}
