package weft.net;

import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.server.ServerEntityLookup;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;
import weft.Picture;
import weft.Switch;
import weft.area.Area;
import weft.area.Areas;
import weft.area.Cause;
import weft.area.Crew;
import weft.area.Here;
import weft.area.Watcher;
import weft.area.Work;
import weft.state.Shared;
import weft.state.TurnState;
import weft.team.Route;
import weft.team.Team;

/**
 * The entity tracker's loop for a level, by several threads. For an entity the tracker reads the entity and the players, and writes only what belongs to that entity's tracker.
 * So the threads take the entities of the list in strips, and what they send goes out in the order of the list ({@link TapeStrips}).
 *
 * <p><b>What stays with the main thread</b>, at its place in that order: entities for which code of a plugin could run, or that reach further than their own tracker. Those are
 * trackers and entities of a plugin's class, maps in frames, passengers who have got off, players with a new velocity while somebody listens to that, and entities that somebody
 * begins or stops to see while somebody listens to that or while their equipment has changed since their last turn. A thread finds that out before it changes anything.</p>
 *
 * <p><b>Beside the chunks.</b> Random ticks and spawning come before the tracker and hardly ever touch an entity that is already there. So the other threads begin with the tracker when
 * the main thread begins with the chunks ({@link #begin}). What they send waits until it is the tracker's turn ({@link #end}), and whoever has come into the world meanwhile is
 * looked at then, as he is at the end of the list. Before code of a plugin runs, before the main thread works for the chunk system, and before it writes an entity that was there
 * ({@link Watcher}), all threads finish with the entities ({@link #finish}). What such code does to one of them is sent in the next tick, as for those that wait for the main thread.</p>
 */
public final class TrackerPass extends Work implements Watcher {

    private static final Switch SWITCH = Switch.of("team.tracker", true);
    /** With fewer entities the threads are not worth waking. */
    public static final int LEAST = Integer.getInteger("weft.team.leastTracked", 192);
    private static final int STRIP = 16;
    private static final Switch BESIDE = Switch.of("team.trackerBeside", true);

    /** Written by the main thread before the others begin, and when they are done. */
    private static boolean running;
    private static Eye[] eyes = {};
    // for the log
    private static long passes;
    private static long entitiesSeen;
    private static long later;
    private static long besides;
    private static long finished;
    private static String lastFinish = "";

    /** The one that runs beside the chunks, from {@link #begin} to {@link #end}. */
    @Nullable
    private static TrackerPass beside;

    /** What a thread needs for itself. */
    public static final class Eye {

        final int slot;
        final IdleScan scan = new IdleScan();
        /** Set when the entity has to wait for the main thread. Nothing was changed. */
        public boolean waits;
        int left;

        private Eye(final int slot) {
            this.slot = slot;
        }
    }

    private final Area area;
    private final ChunkMap map;
    private final ViewTracker view;
    private final Entity[] entities;
    private final int size;
    private final int strips;
    private final int threads;
    private final boolean idle = IdleTracking.SWITCH.on();
    private final AtomicInteger next = new AtomicInteger();
    private final AtomicInteger inside = new AtomicInteger();
    private volatile boolean closed;
    @Nullable
    private volatile Throwable failure;

    // beside the chunks. Main thread
    private final ArrayList<Entity> added = new ArrayList<>();
    private boolean done;
    @Nullable
    private Watcher watch;
    private final AtomicBoolean woken = new AtomicBoolean(true);

    private TrackerPass(final Area area, final ChunkMap map, final ViewTracker view, final Entity[] entities, final int size, final int threads) {
        this.area = area;
        this.map = map;
        this.view = view;
        this.entities = entities;
        this.size = size;
        this.strips = (size + STRIP - 1) / STRIP;
        this.threads = threads;
    }

    /** Of the calling thread, or null if one thread runs the tracker. */
    @Nullable
    public static Eye eye() {
        return running ? Here.now().eye : null;
    }

    private static boolean isWorthwhile() {
        return SWITCH.on() && weft.team.Team.isUsed() && Tape.SWITCH.on() && Crew.parallelism() > 1 && !Crew.isBusy() && Crew.isOwner();
    }

    /** The tracker runs soon: wakes the threads, which takes longer than a thread needs for its first strip. */
    public static void soon(final ServerLevel level) {
        if (!BESIDE.on() && isWorthwhile() && level.players().size() > 1 && ((ServerEntityLookup)level.moonrise$getEntityLookup()).trackerEntities.size() >= LEAST) {
            Crew.hold(Crew.teamSize() - 1);
        }
    }

    /** Whether several threads can run the tracker of this area in this tick, or of the whole level. Main thread, which runs the area. */
    private static boolean isPossible(final Area area, final int size) {
        if (size < LEAST || area.ownsLists() && !(area.crowded && area.route.shares(Route.TRACKER)) || Here.now().area != area || !isWorthwhile()) {
            return false;
        }
        for (final ServerPlayer player : area.ownsLists() ? area.players() : area.level.players()) { // code of a plugin that takes the packets
            if (player.connection == null || player.connection.getClass() != ServerGamePacketListenerImpl.class && player.moonrise$getChunkLoader() != null) {
                return false;
            }
        }
        return true;
    }

    /** @return null if nobody was looked at, and the caller has to do it */
    @Nullable
    private static TrackerPass open(final Area area, final ViewTracker view, final Entity[] entities, final int size) {
        if (!view.isServerOnly()) {
            return null;
        }
        final int threads = Crew.teamSize();
        final TrackerPass pass = new TrackerPass(area, area.level.getChunkSource().chunkMap, view, entities, size, threads);
        if (!TapeStrips.open(area.level, threads, pass.strips + 1)) { // and one for what the main thread does afterwards
            return null;
        }
        if (eyes.length < threads) {
            final Eye[] more = new Eye[threads];
            for (int i = 0; i < threads; ++i) {
                more[i] = i < eyes.length ? eyes[i] : new Eye(i);
            }
            eyes = more;
        }
        view.setShared(true);
        running = true;
        ++passes;
        entitiesSeen += size;
        return pass;
    }

    /** The main thread takes part until every entity was looked at. What was sent still waits. */
    private void join() {
        if (this.done) {
            return;
        }
        this.done = true;
        try {
            this.take(0);
        } finally {
            this.closed = true;
            final long start = Picture.start();
            while (this.inside.get() != 0) {
                Thread.onSpinWait();
            }
            Picture.end(Picture.Piece.LAST, 1, start);
            Crew.withdraw();
            running = false;
            this.view.setShared(false);
        }
    }

    private void throwFailure() {
        if (this.failure != null) {
            throw TrackerPass.<RuntimeException>unchecked(this.failure);
        }
    }

    /**
     * Main thread, which runs the area, after {@link ViewTracker#begin}.
     *
     * @return false if nobody was looked at, and the caller has to do it
     */
    public static boolean run(final Area area, final ViewTracker view, final Entity[] entities, final int size) {
        final TrackerPass pass = asked != area && isPossible(area, size) ? open(area, view, entities, size) : null; // it was found that one thread is faster
        if (pass == null) {
            return false;
        }
        try {
            Crew.publish(pass, pass.threads - 1);
            pass.join();
        } finally {
            TapeStrips.close();
        }
        pass.throwFailure();
        return true;
    }

    // ---- beside the chunks

    /** Any thread, while the main thread waits, before {@link #begin}: what has changed about the players since the last tick. */
    public static void ahead(final Area area) {
        if (BESIDE.on() && ViewTracker.enabled() && area.view().wasServerOnly()) {
            area.view().beginAhead(area.level, area.ownsLists() ? area.players() : null);
        }
    }

    /** Before the chunks of the area tick: the other threads begin with the tracker. Main thread, which runs the area. */
    public static void begin(final Area area) {
        if (beside != null) { // after a failure
            end(beside.area);
        }
        final ReferenceList<Entity> entities = area.ownsLists() ? area.tracked() : ((ServerEntityLookup)area.level.moonrise$getEntityLookup()).trackerEntities;
        if (!BESIDE.on() || !isPossible(area, entities.size()) || area.watch != null && !ChunkSends.isWatcher(area.watch)) {
            return;
        }
        final ChunkMap map = area.level.getChunkSource().chunkMap;
        if (!Tape.MAIN.isTicking() || !area.view().wasServerOnly()) {
            return;
        }
        if (area.comparesEach()) {
            asked = area;
            if (!area.trackerWorth.wantsTeam()) {
                return;
            }
        }
        final long start = System.nanoTime();
        final TrackerPass pass = open(area, map.weft$beginTracker(area), entities.getRawDataUnchecked(), entities.size());
        if (pass == null) {
            return;
        }
        ++besides;
        beside = pass;
        pass.watch = area.watch;
        area.watch = pass;
        Areas.askInPass(true);
        pass.woken.set(false);
        Crew.publish(pass, 1); // that one wakes the others
        spent = System.nanoTime() - start;
    }

    /** Where plugins hear many turns the other threads are cold and little is left for them: there it is compared how long the server thread needs with them and without. Null if they could not help. */
    @Nullable
    private static Area asked;
    /** What {@link #begin} and {@link #finish} have taken of the server thread. */
    private static long spent;

    /** The server thread is done with the tracker of the area that it runs, and has needed so long since the chunks. */
    public static void over(final Area area, final boolean byTeam, final long nanos) {
        if (asked == area) {
            area.trackerWorth.compare(nanos + spent, byTeam, Crew.parallelism());
        }
        asked = null;
        spent = 0L;
    }

    /** Whether {@link #begin} has begun with the tracker of this area, and {@link #end} has to be called. */
    public static boolean isBeside(final Area area) {
        return beside != null && beside.area == area;
    }

    /**
     * Code that nobody knows is about to run on the main thread, or something is about to be written that the tracker reads. Afterwards no other thread looks at an entity, and
     * nobody will in this tick but the main thread.
     */
    public static void finish(final String why) {
        final TrackerPass pass = beside;
        if (pass != null && !pass.done && Crew.isOwner()) {
            ++finished;
            lastFinish = why;
            final long start = System.nanoTime();
            pass.join();
            spent += System.nanoTime() - start;
        }
    }

    /** An entity has come into the list of the tracker. Its area is known before. */
    public static void added(final Entity entity) {
        final TrackerPass pass = beside;
        if (pass != null && pass.area.level == entity.level() && (!pass.area.ownsLists() || entity.weft$area.current() == pass.area)) {
            pass.added.add(entity);
        }
    }

    /** It is the tracker's turn: everything goes out in the order of the list, those who came last at the end. Main thread, which runs the area. */
    public static void end(final Area area) {
        final TrackerPass pass = beside;
        boolean keeps = false;
        try {
            final long start = System.nanoTime();
            final long x15h = weft.Timings.start(); ChangedBlocks.help(); weft.Timings.end(weft.Timings.Phase.X_BLOCKS_HELP, x15h); // the others are still at the entities
            final long blocks = System.nanoTime() - start;
            final long x15j = weft.Timings.start(); pass.join(); weft.Timings.end(weft.Timings.Phase.X_TRACKER_JOIN, x15j);
            final long rest = System.nanoTime();
            final long x15b = weft.Timings.start(); ChangedBlocks.end(); weft.Timings.end(weft.Timings.Phase.X_BLOCKS_END, x15b);
            spent -= blocks + System.nanoTime() - rest; // with one thread the tracker does not do that
            keeps = KEEPS.on() && pass.failure == null && Team.sendsKept(area);
            if (keeps) {
                pass.endInStrip();
            }
        } finally {
            final long x15c = weft.Timings.start();
            pass.unwatch();
            if (!keeps || !TapeStrips.keep()) {
                TapeStrips.close(); // nothing if it was done before
            }
            weft.Timings.end(weft.Timings.Phase.X_TRACKER_STRIPS, x15c);
            beside = null;
        }
        pass.throwFailure();
        pass.lookAtOthers(); // nobody any more if they were looked at before
        TrackerBatch.finish();
    }

    /** What the threads have sent goes out when they are at the turns of the entities already, see {@link TapeStrips#keep}. */
    private static final Switch KEEPS = Switch.of("crowd.trackersends", true);

    /** Main thread, when everybody else is done: whoever has something to send comes behind all strips. */
    private void endInStrip() {
        final Here here = Here.now();
        final TapeStrip before = here.turn.strip;
        final TapeStrip tape = TapeStrips.of(0);
        here.turn.strip = tape;
        tape.begin(this.strips);
        try {
            this.lookAtOthers();
        } finally {
            TapeStrips.end(tape, this.strips);
            here.turn.strip = before;
        }
    }

    /** Main thread: those that have come since the threads began. */
    private void lookAtOthers() {
        for (int i = 0; i < this.added.size(); ++i) {
            final Entity entity = this.added.get(i);
            final ChunkMap.TrackedEntity tracker = entity.moonrise$getTrackedEntity();
            if (tracker != null && entity.level() == this.area.level) {
                this.map.weft$track(tracker, entity, this.idle);
            }
        }
        this.added.clear();
    }

    /** See {@link ChunkSends#stop}. */
    static void stop() {
        final TrackerPass pass = beside;
        if (pass != null) {
            pass.join();
            beside = null;
            pass.unwatch();
        }
    }

    /** Whoever has watched the area before does not any more. */
    static void forget(final Watcher watcher) {
        if (beside != null && beside.watch == watcher) {
            beside.watch = null;
        }
    }

    private void close() {
        this.unwatch();
        TapeStrips.close(); // nothing if it was done before
    }

    private void unwatch() {
        if (this.area.watch == this) {
            this.area.watch = this.watch;
            Areas.askInPass(false);
        }
    }

    /** An entity that the tracker has looked at in this tick. */
    private boolean isOld(final Entity entity) {
        return entity.moonrise$getTrackedEntity() != null && !this.added.contains(entity);
    }

    @Override
    public void writes(final Here here, final Entity entity, final Cause cause) {
        if (!here.ofAreaThread && here.eye == null && !this.done && this.isOld(entity)) {
            finish(cause.name());
        }
    }

    @Override
    public void changesLists(final Here here, final Entity entity) {
        if (!here.ofAreaThread && here.eye == null && this.isOld(entity)) {
            finish("lists");
            ChunkSends.beforeTape();
            ChangedBlocks.end();
            TapeStrips.close(); // he may go now, and whoever has just begun to see him has to hear of that first
        }
    }

    @Override
    public void outside(final Here here, final Cause cause, @Nullable final BlockPos pos) {
        ChunkSends.outside(here, cause, pos);
    }

    @Override
    public void looksAt(final Here here, final Entity entity) {
    }

    @Override
    public void searches(final Here here, final Object type, final AABB box) {
    }

    @Override
    public void asked(final Here here, final AABB box) {
    }

    @Override
    public void looksAtPoints(final Here here) {
    }

    /** For the log: passes, entities, and how many of them had to wait for the main thread. */
    public static String report() {
        for (final Eye eye : eyes) {
            later += eye.left;
            eye.left = 0;
        }
        return "tracker: " + passes + " passes, " + entitiesSeen + " entities, " + later + " left to the main thread; beside the chunks " + besides
            + "; " + ChangedBlocks.report() + "; finished early " + finished + (finished == 0L ? "" : ", last because of " + lastFinish);
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> T unchecked(final Throwable thrown) throws T {
        throw (T)thrown;
    }

    // ---- every thread

    @Override
    protected void work() {
        if (this.closed) {
            return;
        }
        if (!this.woken.getAndSet(true)) {
            Crew.spread(this.threads - 1);
        }
        final int slot = Crew.slot();
        while (!this.closed && slot < this.threads) {
            if (Crew.isAsideFor(slot)) { // the plan of the turns: one thread has to make it, and only this one will. The main thread does not wait for that here
                Crew.runAside();
            }
            this.inside.getAndIncrement();
            try {
                if (this.closed || this.takeBeside(slot)) {
                    return;
                }
            } finally {
                this.inside.getAndDecrement();
            }
        }
    }

    private boolean takeBeside(final int slot) {
        final Here here = Here.now();
        final TurnState state = TurnState.now();
        here.area = this.area;
        state.area = Shared.isShared() ? this.area.areaState() : null;
        try {
            return this.take(slot);
        } finally {
            here.area = null;
            state.area = null;
        }
    }

    /** @return false if this thread has something else to do first */
    private boolean take(final int slot) {
        final Here here = Here.now();
        final Eye eye = eyes[slot];
        final TapeStrip tape = TapeStrips.of(slot);
        final TapeStrip before = here.turn.strip; // the main thread can be anywhere, see finish
        here.eye = eye;
        here.turn.strip = tape;
        eye.scan.start(this.entities, this.size, this.view);
        try {
            for (int strip; this.failure == null && (strip = this.next.getAndIncrement()) < this.strips; ) {
                final long start = Picture.start();
                tape.begin(strip);
                this.look(strip * STRIP, Math.min(this.size, (strip + 1) * STRIP), eye);
                TapeStrips.end(tape, strip);
                Picture.end(Picture.Piece.TRACK, strip, start);
                if (Crew.isAsideFor(slot)) {
                    return false;
                }
            }
        } catch (final Throwable thrown) {
            this.failure = thrown;
        } finally {
            eye.scan.finish();
            here.newViewers.clear();
            here.eye = null;
            here.turn.strip = before;
        }
        return true;
    }

    /** Main thread. A listener that it has called for an entity before this one can have removed this one, or taken it to another level: then its old tracker has nothing to say. */
    private void trackLater(final ChunkMap.TrackedEntity tracker, final Entity entity) {
        if (entity.moonrise$getTrackedEntity() == tracker && entity.moonrise$getChunkData() != null) {
            this.map.weft$track(tracker, entity, this.idle);
        }
    }

    private void look(final int from, final int to, final Eye eye) {
        if (this.idle) {
            eye.scan.prepare(from, to);
        }
        for (int i = from; i < to; ++i) {
            final Entity entity = this.entities[i];
            final ChunkMap.TrackedEntity tracker = entity.moonrise$getTrackedEntity();
            if (tracker == null || this.idle && eye.scan.isIdle(tracker, entity)) {
                continue;
            }
            if (tracker.weft$needsServerThread() || !this.map.weft$trackBeside(tracker, entity, eye, this.idle)) {
                eye.waits = false;
                ++eye.left;
                TapeStrip.take(() -> this.trackLater(tracker, entity));
            }
        }
    }
}
