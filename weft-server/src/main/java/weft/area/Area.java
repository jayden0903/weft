package weft.area;

import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.common.util.WorldUtil;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.server.ServerEntityLookup;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.LockSupport;
import javax.annotation.Nullable;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockEventData;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.world.level.entity.EntityTickList;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.ticks.LevelTicks;

/**
 * Cells of 4 x 4 chunks that touch, with everything in them. Nothing in it can reach another area within a tick. One thread at a
 * time runs it (or a team, package C), from {@link Here#enter} to {@link Here#leave}, and only that one may write what belongs to it: its lists, its
 * entities, its blocks. The only other one is the main thread during a lane turn, while the area is at rest.
 *
 * <p><b>At rest.</b> The thread that runs an area can only stop between two turns ({@link #between}) or in a turn that stands at a call ({@link
 * #atCall}). The main thread asks for it with {@link weft.lane.Lane#reach(Area)}. Handshake: the runner writes its state and then looks whether somebody wants the
 * area at rest, the main thread writes that and then looks at the state. Both are volatile, so one of them sees the other.</p>
 *
 * <p>For now there is one for each level, and its lists are those of the level.</p>
 */
public final class Area {

    /** What the thread is doing that runs an area. */
    public enum State {
        /** No turn has begun, or none is in the middle of anything: main may write. */
        REST,
        /** A turn is running. */
        RUN,
        /** Its turn stands at a call and waits for the main thread, which may write. */
        CALL,
        /** Only in a team: a turn waits for the write right, or for another turn that it touches. It goes on without the main thread. */
        WAIT
    }

    private static final long SPIN_NANOS = 20_000L;

    public final ServerLevel level;
    /** Never used again in this level. */
    public final int id;

    private volatile State state = State.REST;
    /** The main thread is in a lane turn that needs this area at rest until it is over. Written by the main thread only. */
    private volatile boolean wanted;
    /** Its thread waits for {@link #release} and has given up its core. */
    private volatile boolean sleeps;
    /** Who runs it, for the watchdog and for {@link #atRest}. */
    @Nullable
    private volatile Here runner;
    /** The area that this one has joined, or null. */
    @Nullable
    private Area successor;

    /** Hears what turns of this area do inside of it, or null. Changed only while the area is at rest. */
    @Nullable
    public Watcher watch = Areas.COUNT ? new Counter() : null;

    /** Parts of a tick in which events can follow each other closely, see {@link weft.lane.Phase}. */
    public final weft.lane.Phase scheduledTicks = new weft.lane.Phase();
    public final weft.lane.Phase chunkTicks = new weft.lane.Phase();
    public final weft.lane.Phase blockEventTicks = new weft.lane.Phase();
    public final weft.lane.Phase blockEntityTicks = new weft.lane.Phase();

    /** Nanoseconds of the last tick: the dearest areas start first. */
    public long cost;

    Area(final ServerLevel level, final int id) {
        this.level = level;
        this.id = id;
    }

    // ---- where

    /**
     * The area that this one is now. Entities and chunks are not told when two areas join, so a reference to an area may be an old one: compare {@code a == b}
     * first, and only if that fails {@code a.current() == b.current()}.
     */
    public Area current() {
        Area area = this;
        while (area.successor != null) {
            area = area.successor;
        }
        return area;
    }

    /** All that this one had belongs to the other one now. Main thread, at the front. */
    void join(final Area successor) {
        this.successor = successor.current();
    }

    /** Whether all loaded land in this box belongs to this area. Land that is not loaded belongs to nobody and does not count. */
    public boolean contains(final Level level, final AABB box) {
        return level == this.level; // A: cells. Up to 64 blocks beyond the cell of the turn there is nothing to ask
    }

    public boolean contains(final Level level, final int chunkX, final int chunkZ) {
        return level == this.level; // A: cells
    }

    // ---- at rest

    /** The thread begins to run turns here. If the main thread wants the area at rest, that comes first. */
    void begin(final Here here) {
        this.runner = here;
        for (;;) {
            this.state = State.RUN;
            if (!this.wanted || !here.ofAreaThread) { // the main thread wants nothing while it runs an area itself
                return;
            }
            this.state = State.REST;
            this.awaitRelease();
        }
    }

    /** The thread runs no more turns here in this tick. */
    void end() {
        this.runner = null;
        this.state = State.REST;
    }

    /** Between two turns, by the thread that runs the area: here the main thread gets it if it wants it. One volatile read if it does not. */
    public void between(final Here here) {
        if (this.wanted && here.ofAreaThread) {
            this.state = State.REST;
            this.awaitRelease();
            this.begin(here);
        }
    }

    /** The turn stands at a call, with everything that a listener may see in place. {@link #resume} ends it. Only {@link weft.lane.Lane} calls these. */
    public void atCall() {
        this.state = State.CALL;
    }

    public void resume(final Here here) {
        this.begin(here);
    }

    /** {@link #resume} for a turn that has borrowed another area: the main thread wants this one only when the turn is over. See {@link weft.lane.Lane.Loan}. */
    public void goOn() {
        this.state = State.RUN;
    }

    /** Whether the main thread may write here now, and may go on to do so if it {@link #want wants} the area. */
    public boolean isAtRest() {
        final State state = this.state;
        return state == State.REST || state == State.CALL;
    }

    public State state() {
        return this.state;
    }

    /** The first half of {@link #want}: the area comes to rest soon, and the main thread has to wait until it {@link #isAtRest is}. */
    public void ask() {
        this.wanted = true;
    }

    /** Main thread, only through {@link weft.lane.Lane#reach(Area)}: returns when the area is at rest. It stays so until {@link #release}. */
    public void want() {
        this.ask();
        while (!this.isAtRest()) {
            Thread.onSpinWait(); // a turn takes microseconds, and nothing it waits for needs the main thread
        }
    }

    public boolean isWanted() {
        return this.wanted;
    }

    public void release() {
        this.wanted = false;
        if (this.sleeps) { // it costs some microseconds to wake a thread, and nearly always it is still looking
            final Here runner = this.runner;
            if (runner != null) {
                LockSupport.unpark(runner.thread);
            }
        }
    }

    private void awaitRelease() {
        final long start = System.nanoTime();
        while (this.wanted) {
            if (System.nanoTime() - start < SPIN_NANOS) {
                Thread.onSpinWait();
            } else {
                this.sleeps = true;
                if (this.wanted) {
                    LockSupport.parkNanos(this, 100_000L);
                }
                this.sleeps = false;
            }
        }
        weft.lane.LaneStats.rested(System.nanoTime() - start); // Weft - lane
    }

    @Nullable
    public Here runner() {
        return this.runner;
    }

    // ---- its lists, each in Paper's order. Only for the thread that runs the area, and for the main thread while it is at rest

    /** Entities that tick. */
    public EntityTickList entities() {
        return this.level.weft$entityTickList();
    }

    /** Entities that players may see. */
    public ReferenceList<Entity> tracked() {
        return ((ServerEntityLookup)this.level.moonrise$getEntityLookup()).trackerEntities;
    }

    /** Entities that are loaded and visible, whether they tick or not. */
    int entityCount() {
        return this.tracked().size();
    }

    public List<TickingBlockEntity> tickers() {
        return this.level.blockEntityTickers;
    }

    /** Chunks near players: random ticks and spawning. */
    public ReferenceList<ServerChunkCache.ChunkAndHolder> tickingChunks() {
        return this.level.moonrise$getPlayerTickingChunks();
    }

    public List<ServerPlayer> players() {
        return this.level.players();
    }

    public LevelTicks<Block> blockTicks() {
        return this.level.getBlockTicks();
    }

    public LevelTicks<Fluid> fluidTicks() {
        return this.level.getFluidTicks();
    }

    public ObjectLinkedOpenHashSet<BlockEventData> blockEvents() {
        return this.level.weft$blockEvents();
    }

    /** Chunks with blocks or light that players have not been told about. */
    public Set<ChunkHolder> changedChunks() {
        return this.level.getChunkSource().weft$changedChunks();
    }

    @Override
    public String toString() {
        return (this.level == null ? "" : WorldUtil.getWorldName(this.level)) + "#" + this.id;
    }
}
