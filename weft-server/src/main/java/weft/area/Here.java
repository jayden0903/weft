package weft.area;

import ca.spottedleaf.moonrise.common.util.TickThread;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.chunk.LevelChunk;
import weft.net.TrackerBatch;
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
    /** Whether it is a helper that works ahead of the tick, see {@link weft.kinds.KindThread}. It has no area, but it is not the server thread either. */
    public final boolean ofKindThread;

    /**
     * The area whose work this thread does, or that called for this lane turn. Null on the main thread between areas, at the front and at the end of a
     * tick and between ticks: then nothing is its own, and it {@link weft.lane.Lane#reach reaches} whatever it touches while areas run. Null on an
     * {@link AreaThread} that has no area: then it is no tick thread, and may only read, for one of the loops of {@link weft.engine.WeftEngine}.
     */
    @Nullable
    public Area area;

    /** Never null. {@link Turn#entity} is null between two turns. The object is reused: do not keep it. */
    public Turn turn = new Turn();

    /** A buffer for {@link weft.net.ViewTracker#different}. */
    public long[] different = {};
    /** Who sees the entity for the first time that this thread looks at in the tracker. Empty at other times. */
    public final java.util.ArrayList<ServerPlayer> newViewers = new java.util.ArrayList<>(0);
    /** For {@link weft.compat.protocollib.Effects}: who gets the particles that this thread sends. Empty between two calls. */
    public final java.util.ArrayList<ServerPlayer> receivers = new java.util.ArrayList<>(0);
    /** Verify mode: how many packets the tracker of this thread has sent. */
    public int broadcasts;

    /** How many locks this thread holds, see {@link weft.lane.Locks}. Has to be 0 at a call. */
    public int locks;

    /** While several threads run the entity tracker: what this one has for that. */
    @Nullable
    public weft.net.TrackerPass.Eye eye;

    /** The packets of the tracker that this thread has not handed over yet. */
    public final TrackerBatch.Open trackerBatches = new TrackerBatch.Open();

    /** The turn has borrowed another area, see {@link weft.lane.Lane.Loan}. Written by the main thread while this one stands at the call. */
    @Nullable
    public weft.lane.Lane.Loan loan;

    /** How often this thread has called for the main thread, and how many nanoseconds it stood still then. */
    public long calls;
    public long waited;
    /** How long the main thread was busy with these calls: written by it while this one stands. */
    public long served;
    /** How many packets of this thread only the main thread may send. */
    public long put;
    /** So many of {@link #calls} were none: the server thread ran these listeners in a whole part of the tick that it did for this thread. */
    public long inParts;
    /** The same numbers when this thread began with the area that it has, and when that was. See {@link weft.lane.HandOver}. */
    public long callsBefore;
    public long waitedBefore;
    public long servedBefore;
    public long since;

    /** How many area threads can have {@link #stamp stamps} that differ. */
    public static final int STAMPS = 64;
    private static final java.util.concurrent.atomic.AtomicInteger MADE = new java.util.concurrent.atomic.AtomicInteger();
    /** On an area thread the number of its turn, negative and different from those of all others: mirrors of items that it makes are safe for the listeners that it calls. See {@link weft.lane.Api#stamp}. */
    public long stamp;

    /** Listeners have run for the turn that this area thread is at, see {@link weft.lane.Lane#endAction}. Written by the main thread while this one stands at the call, and by this one. */
    public volatile boolean speaks;

    /** See {@link weft.ai.BrainPlan#started}. */
    public boolean startsBehaviours;

    public Here(final TickThread thread) {
        this.thread = thread;
        this.ofAreaThread = thread instanceof AreaThread;
        this.ofKindThread = thread instanceof weft.kinds.KindThread;
        this.stamp = this.ofAreaThread ? -1L - (MADE.getAndIncrement() & STAMPS - 1) : 0L;
        if (this.ofAreaThread) this.turn.tape = weft.net.Tape.create();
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

    /** Whether the calling thread is a tick thread that runs the area of this entity, or everything. */
    public static boolean runs(final net.minecraft.world.entity.Entity entity) {
        final Here here = orNull();
        if (here == null || !here.isTicking()) {
            return false;
        }
        final Area area = here.area;
        final Area other = entity.weft$area;
        return area == null || other == null || other == area || other.current() == area.current();
    }

    /**
     * Whether nobody else can run this area while the calling thread goes on: it runs the area itself, or that rests for the lane turn of the server thread or for a turn that has
     * borrowed it. For places that can not wait for it, because they hold a lock: they have to put off what they want to do there.
     */
    public static boolean holds(@Nullable final Area area) {
        final Here here = Areas.isAsking() ? orNull() : null;
        if (here == null || area == null) {
            return true;
        }
        final Area now = area.current();
        if (here.area != null && (here.area.current() == now || here.area.team != null)) { // all others are at rest while a team runs
            return true;
        }
        return here.ofAreaThread ? weft.lane.Lane.hasBorrowed(here, now) : !AreaRun.isBeside() || now.isWanted() && now.isAtRest();
    }

    /** By thread. Not the opposite of "is the server thread": there are other threads as well. */
    public static boolean onAreaThread() {
        return Thread.currentThread() instanceof AreaThread;
    }

    /** The one server thread. For work that Paper gives to it and that others must leave to it: tasks, chunks that change their status. */
    public static boolean onServerThread() {
        return Thread.currentThread() instanceof final TickThread thread && !thread.weft$here.ofAreaThread && !thread.weft$here.ofKindThread;
    }

    /** Whether the server's own checks let this thread write: the server thread always, an area thread while it has an area. */
    public boolean isTicking() {
        return !this.ofAreaThread || this.area != null;
    }

    /**
     * Whether the calling thread may use the connection of a player as Paper's server thread does: his area is its own, or nobody else runs. All others send as a thread of a
     * plugin does.
     *
     * @param player null for somebody who is in no level yet
     */
    public static boolean owns(@Nullable final ServerPlayer player) {
        if (!(Thread.currentThread() instanceof final TickThread thread)) {
            return false;
        }
        final Here here = thread.weft$here;
        if (!Areas.isAsking() || !here.isTicking()) {
            return here.isTicking();
        }
        final Area area = player == null ? null : player.weft$area;
        return area == here.area || area == null && !here.ofAreaThread || area != null && here.area != null && area.current() == here.area.current();
    }

    /** Whether the area that this thread runs has the chunk. Always true for the server thread while it runs none. */
    public static boolean ownsChunk(final LevelChunk chunk) {
        final Here here = orNull();
        return here == null || here.area == null || !here.area.ownsLists() || chunk.weft$area != null && chunk.weft$area.current() == here.area.current();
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
        if (this.speaks) {
            weft.lane.Lane.endAction(this);
        }
        this.area = null;
        area.end();
    }

    @Override
    public String toString() {
        return this.thread.getName();
    }
}
