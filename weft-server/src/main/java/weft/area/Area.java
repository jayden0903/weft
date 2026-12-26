package weft.area;

import ca.spottedleaf.moonrise.common.list.IteratorSafeOrderedReferenceSet;
import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.common.util.SimpleThreadUnsafeRandom;
import ca.spottedleaf.moonrise.common.util.WorldUtil;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.server.ServerEntityLookup;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.BlockEventData;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.world.level.entity.EntityTickList;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.ticks.LevelTicks;
import weft.net.ChunkShare;
import weft.net.IdleScan;
import weft.net.ViewTracker;
import weft.spawn.SpawnLoop;
import weft.state.AreaState;
import weft.team.Team;
import weft.world.RandomTicks;
import weft.world.TickTable;

/**
 * Cells of 4 x 4 chunks that touch, with everything in them. Nothing in it can reach another area within a tick. One thread at a
 * time runs it (or a team, package C), from {@link Here#enter} to {@link Here#leave}, and only that one may write what belongs to it: its lists, its
 * entities, its blocks. The only other one is the main thread during a lane turn, while the area is at rest.
 *
 * <p><b>At rest.</b> The thread that runs an area can only stop between two turns ({@link #between}) or in a turn that stands at a call ({@link
 * #atCall}). The main thread asks for it with {@link weft.lane.Lane#reach(Area)}. Handshake: the runner writes its state and then looks whether somebody wants the
 * area at rest, the main thread writes that and then looks at the state. Both are volatile, so one of them sees the other.</p>
 *
 * <p><b>Its lists</b> are its own while the level is divided ({@link AreaMap#isDivided}): nobody splits or joins them in a tick, they change with each entity and
 * chunk that comes or goes. An undivided level is one area, whose lists are those of the level.</p>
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
    /** The main thread waits until it is at rest and has given up its core. Written by the main thread only. */
    private volatile boolean awaited;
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

    /** Set while several threads run this area, by the main thread before they begin and after they are done. Then it knows who stands and who runs. */
    @Nullable
    public Team team;

    /** So dear in this tick that a team runs it, when the others are done: see {@link AreaRun}. */
    public boolean crowded;
    /** Which kinds of work the team gets then. */
    public final weft.team.Route route = new weft.team.Route();
    /** The last tick in which it was. */
    int crowdedAt = -2;
    /** Until this pass of the {@link Team} one thread runs the turns of the entities here, and the second halves of the players. */
    public int teamRestsUntil;
    public int playersRestUntil;
    /** Whether a team is worth it for the second halves of the players, if plugins hear many of the turns here. */
    public final weft.team.Worth playersWorth = new weft.team.Worth();
    /** There is no other area, and a team is not worth it for everything here: {@link TeamGain} is not asked. For the ticks in which it is {@link #crowded}. */
    boolean onItsOwn;
    /** The same as for the players for the tracker. */
    public final weft.team.Worth trackerWorth = new weft.team.Worth();

    static final int BEFORE_ENTITIES = 0;
    static final int ENTITIES = 1;
    static final int CONNECTIONS = 2;
    /** How far its tick is. For {@link AreaRun#changedLevel}: whoever runs the area writes it, and the main thread reads it when it does something for that one. */
    int step;

    /** Nanoseconds of the last tick, for one thread: the dearest areas start first. */
    public long cost;
    /** That much of {@link #cost} were packets of players that had come during the tick, see {@link PacketRound#drain}. */
    long drained;
    /** What plugins do in it. */
    final Loud loud = new Loud();
    /** What a team is good for here, for each number of threads. */
    @Nullable
    private TeamGain[] gains;
    /** Its place in {@link AreaMap#all}, and its line in the {@link Slate}. None before the first front. */
    int index = -1;
    /** So many of its connections have ticked in this tick and are still there. */
    int ticked;
    /** For {@link Trace}: on which thread and when. */
    int ranOn;
    long startedAt;
    /** Without its second half, if that came later. */
    long took;
    int secondOn;
    /** Where the thread that ran it last in this tick writes. Another one that goes on hands it over first, see {@link AreaRun#again}. */
    @Nullable
    weft.net.Tape tape;
    long secondAt;
    long tookSecond;
    long[] marks;

    // ---- its own, null in the area that is a whole level

    /** The loaded cells. Server thread. */
    final ArrayList<AreaMap.Cell> cells = new ArrayList<>();
    /** Another one only in {@link #forget}, like all others here that are not final. */
    @Nullable
    EntityTickList entities;
    @Nullable
    ReferenceList<Entity> tracked;
    @Nullable
    final Tickers tickers;
    @Nullable
    private final LevelTicks<Block> blockTicks;
    @Nullable
    private final LevelTicks<Fluid> fluidTicks;
    @Nullable
    private ObjectLinkedOpenHashSet<BlockEventData> blockEvents;
    /** Block events of chunks that do not tick yet. */
    public final ArrayList<BlockEventData> waitingEvents = new ArrayList<>(0);
    @Nullable
    private Set<ChunkHolder> changedChunks;
    /**
     * Another number whenever something may have changed that the marks of its players in the {@link TickTable} are made from: where they stand, whether they are spectators, how far away mobs may appear around
     * them, and which mobs are full for them. For whoever runs the area.
     */
    public int playerMarks;

    /** Before or after such a change for a player. By the thread that runs his area. */
    public static void marksChange(final ServerPlayer player) {
        final Area area = player.weft$area;
        if (area != null) {
            ++area.current().playerMarks;
        }
    }

    /** Its players, in the order of the level. Replaced, not changed. Volatile: threads that do not run the area look at it for packets, see {@link PacketRound#isWaiting}. */
    volatile List<ServerPlayer> players = List.of();
    @Nullable
    private final TickTable table;
    @Nullable
    final AreaState caches;
    @Nullable
    private IdleScan idleScan;
    /** What its tracker knows about its players. */
    @Nullable
    private ViewTracker view;
    @Nullable
    private ChunkShare chunkShare;
    @Nullable
    private SpawnLoop spawnLoop;
    @Nullable
    private SimpleThreadUnsafeRandom simpleRandom;
    /** The connections whose players it has in this tick, in the order in which Paper ticks them. */
    public final ArrayList<Connection> connections = new ArrayList<>(0);
    /** What {@link PacketRound} has given it. */
    final ArrayList<net.minecraft.server.TickTask> packets = new ArrayList<>(0);
    /** Those of them that it could not handle, because the player was not here any more. */
    final ArrayList<net.minecraft.server.TickTask> leftPackets = new ArrayList<>(0);
    long packetsHandled;
    /** Chunks and players that are due to be saved, for the end of its next tick. Filled by the server thread while no area runs, see {@link AreaRun#saveLater}. */
    final ArrayList<Runnable> saves = new ArrayList<>(0);
    /** The part of what is limited for the whole level. */
    public final Budgets budgets = new Budgets();
    /** It has not come to its entities yet, see {@code ServerLevel.isHandlingTick}. */
    public boolean handlingTick;
    /** Entities got into the list out of order. */
    boolean unsorted;
    /** Land was unloaded, so it may have fallen apart. */
    boolean mayHaveParts;
    /** Since when it has parts that do not touch, or -1. */
    int partsSince = -1;
    /** Its cell with the smallest coordinates: seeds and the order of the areas do not depend on what was loaded first. */
    long place;
    boolean landChanged;
    /** For all random numbers of this tick. */
    long seed;
    private int steps;
    private int randomPlace;
    private long lastNumber;
    /** See {@link weft.spawn.MobLedger#countInArea}. */
    public int nextLedgerCheck;
    long subTicks;
    private int nextEntityId;
    private int endEntityId;
    /** Since the last front, second halves and packets included. */
    private int usedEntityIds;

    Area(final ServerLevel level, final int id, final boolean ownsLists) {
        this.level = level;
        this.id = id;
        if (!ownsLists) {
            this.entities = null;
            this.tracked = null;
            this.tickers = null;
            this.blockTicks = null;
            this.fluidTicks = null;
            this.blockEvents = null;
            this.changedChunks = null;
            this.table = null;
            this.caches = null;
            this.idleScan = null;
            this.view = null;
            this.chunkShare = null;
            return;
        }
        this.entities = new EntityTickList();
        this.tracked = new ReferenceList<>(new Entity[0]);
        this.tickers = new Tickers(level);
        this.blockTicks = level.getBlockTicks().weft$forArea();
        this.fluidTicks = level.getFluidTicks().weft$forArea();
        this.blockEvents = new ObjectLinkedOpenHashSet<>();
        this.changedChunks = new ReferenceOpenHashSet<>();
        this.simpleRandom = new SimpleThreadUnsafeRandom(id);
        this.table = level.weft$tickTable == null ? null : new TickTable(level, new RandomTicks(level, this.simpleRandom), this);
        this.caches = new AreaState(level);
        this.idleScan = new IdleScan();
        this.view = new ViewTracker(level.getChunkSource().chunkMap.weft$numbers);
        this.chunkShare = new ChunkShare();
    }

    /** Whether it has lists of its own: then it is a part of a divided level. */
    public boolean ownsLists() {
        return this.entities != null;
    }

    /** @return whether it is another one now */
    boolean findPlace() {
        this.landChanged = false;
        final long before = this.place;
        this.place = Long.MAX_VALUE;
        for (final AreaMap.Cell cell : this.cells) {
            this.place = Math.min(this.place, ((long)cell.x << 32) + cell.z); // signed: from west to east
        }
        return this.place != before;
    }

    // ---- numbers

    /** Grows with each call, also from tick to tick over all areas: the place of an entity or block entity in a list when two areas join. */
    long nextNumber() {
        return this.lastNumber = Math.max(this.lastNumber + 1L, (long)MinecraftServer.currentTick << 24);
    }

    void countFrom(final Area other) {
        this.lastNumber = Math.max(this.lastNumber, other.lastNumber);
    }

    public long nextSubTick() {
        return this.subTicks++;
    }

    /** As {@code Level.randValue}. */
    public int nextRandomPlace() {
        return this.randomPlace = this.randomPlace * 3 + 1013904223;
    }

    /** How many ids it should be given for the entities of its next tick, or 0 if it has enough. */
    int wantedEntityIds() {
        final int wanted = Math.max(16, 2 * this.usedEntityIds);
        return this.endEntityId - this.nextEntityId < wanted ? wanted : 0;
    }

    /** Server thread at the front: ids for the entities that this area may create, so that they do not depend on what other areas do meanwhile. */
    void giveEntityIds(final int wanted) {
        this.endEntityId = Entity.weft$takeIds(wanted);
        this.nextEntityId = this.endEntityId - wanted;
    }

    /** By whoever runs the area. */
    public int nextEntityId() {
        ++this.usedEntityIds;
        return this.nextEntityId < this.endEntityId ? this.nextEntityId++ : Entity.weft$takeIds(1) - 1;
    }

    /** At the beginning of its tick, by whoever runs it: what the main thread has given it at the front. */
    void readSlate(final AreaMap map) {
        this.subTicks = map.subTicks;
        this.budgets.readFrom(map.slate, this.index);
        this.ticked = 0;
        this.usedEntityIds = 0; // not at the end of its tick: with many threads its second half comes after that, and the ids would depend on their number
    }

    /** At the end of its tick, by whoever runs it: what the main thread has to know. */
    void writeSlate(final AreaMap map) {
        map.slate.write(this);
        if (!this.waitingEvents.isEmpty()) {
            map.eventsWait = true;
        }
    }

    /** Nanoseconds that its next tick will take, without a second half that comes later. */
    long forecast() {
        return this.took;
    }

    /** For {@link AreaMap#nowhere}: whether nothing is in its lists that could tick there. Block entities can not without a FULL chunk. */
    boolean isIdle() {
        return this.players.isEmpty() && this.entities.weft$entities().size() == 0 && this.tracked.size() == 0 && this.blockEvents.isEmpty()
            && this.changedChunks.isEmpty();
    }

    /** Whoever runs the area. */
    public void tickBlockEntities(final Here here) {
        this.tickers.tick(here);
    }

    /** At the beginning of its tick, by whoever runs it. */
    void seed(final long levelSeed) {
        this.seed = HashCommon.murmurHash3(levelSeed + this.place * 0x9E3779B97F4A7C15L);
        this.steps = 0;
        this.randomPlace = (int)(this.seed >>> 32);
        this.simpleRandom.setSeed(HashCommon.murmurHash3(this.seed));
        this.spawnLoop().seed(HashCommon.murmurHash3(this.seed ^ 0x9E3779B97F4A7C15L));
    }

    /** After a pass of a team, by the main thread: the entities that came in it have their numbers in the order of the list, not in that of the threads. */
    public void numberFrom(final int place) {
        if (this.ownsLists()) {
            final IteratorSafeOrderedReferenceSet<Entity> list = this.entities.weft$entities();
            for (int i = place, end = list.weft$end(); i < end; ++i) {
                final Entity entity = list.rawGet(i);
                if (entity != null) {
                    entity.weft$tickNumber = this.nextNumber();
                }
            }
        }
    }

    /** The first number for the scheduled ticks of a pass, after so many have been given out in another way. */
    public long subTicks(final long used) {
        return this.ownsLists() ? this.subTicks += used : this.level.weft$useSubTicks(used);
    }

    /** For the turns of its entities: they add their ids. */
    public long entitySeed() {
        return this.seed;
    }

    /** The next step of its tick that is nobody's turn, with random numbers of its own. Ends with {@link weft.turn.Turn#end}. */
    void beginWork(final Here here) {
        here.turn.beginWork(this.seed, ++this.steps);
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

    /** Whether plugins hear so many of the turns here that a team would stand still most of the time: then it is measured for each list of turns whether one thread is faster. */
    public boolean isLoud() {
        return this.loud.calls * weft.lane.HandOver.LEAST > 0.1 * this.loud.own;
    }

    /** Whether each kind of work, the tracker, the entities and the players, is compared on its own with a team and without. Not where a {@link weft.team.Route} says it. */
    public boolean comparesEach() {
        return !weft.team.Route.isOn() && (this.onItsOwn || this.isLoud());
    }

    /** All that this one had belongs to the other one now. Main thread, at the front. */
    void join(final Area successor) {
        this.successor = successor.current();
        this.successor.loud.join(this.loud);
        this.successor.route.joined();
    }

    /**
     * It has joined another one before this tick, and its lists have moved there. Whoever was here and is dead now still points to it, and an item keeps who has thrown it, a plugin what it likes: then
     * nobody else who was here, and no land, may be kept by that.
     */
    void forget() {
        this.players = List.of();
        this.forgetOrder();
        this.connections.clear();
        this.waitingEvents.clear();
        this.spawnLoop = null;
        this.team = null;
        if (this.ownsLists()) {
            if (this.entities.weft$cards != null) {
                this.entities.weft$cards.end();
            }
            this.entities = new EntityTickList();
            this.tracked = new ReferenceList<>(new Entity[0]);
            this.blockEvents = new ObjectLinkedOpenHashSet<>(0);
            this.changedChunks = new ReferenceOpenHashSet<>(0);
            this.caches.players = null;
            this.caches.landChanged();
            this.view = null;
            this.idleScan = null;
            this.chunkShare = null;
        }
    }

    /** Whether all loaded land in this box belongs to this area. Land that is not loaded belongs to nobody and does not count. */
    public boolean contains(final Level level, final AABB box) {
        return level == this.level && (!this.ownsLists() || this.level.weft$areas.contains(this, box));
    }

    public boolean contains(final Level level, final int chunkX, final int chunkZ) {
        if (level != this.level) {
            return false;
        }
        if (!this.ownsLists()) {
            return true;
        }
        final Area area = this.level.weft$areas.at(chunkX, chunkZ);
        return area == null || area == this || area.current() == this.current();
    }

    // ---- at rest

    /** The thread begins to run turns here. If the main thread wants the area at rest, that comes first. */
    void begin(final Here here) {
        if (this.team != null) {
            return;
        }
        this.runner = here;
        for (;;) {
            this.state = State.RUN;
            if (!this.wanted || !here.ofAreaThread) { // the main thread wants nothing while it runs an area itself
                return;
            }
            this.rests(State.REST);
            this.awaitRelease();
        }
    }

    /** The main thread may write here from now on. If it sleeps until then, it goes on now: it looked at the state after it had written that it sleeps. */
    private void rests(final State state) {
        this.state = state;
        if (this.awaited) {
            weft.lane.Lane.wakeWaiting();
        }
    }

    /** Main thread, only for {@link weft.lane.Lane}: sleeps until the area comes to rest. It can also return before that. */
    public void sleepUntilRest() {
        this.awaited = true;
        if (!this.isAtRest()) {
            weft.engine.Nap.untilWoken(this);
        }
        this.awaited = false;
    }

    /** The thread runs no more turns here in this tick. */
    void end() {
        if (this.team != null) {
            return; // the main thread is only between two turns
        }
        this.runner = null;
        this.rests(State.REST);
    }

    /** Between two turns, by the thread that runs the area: here the main thread gets it if it wants it. One volatile read if it does not. */
    public void between(final Here here) {
        if (this.wanted && here.ofAreaThread) {
            this.rests(State.REST);
            this.awaitRelease();
            this.begin(here);
        }
    }

    /** The turn stands at a call, with everything that a listener may see in place. {@link #resume} ends it. Only {@link weft.lane.Lane} calls these. */
    public void atCall() {
        if (this.team != null) {
            this.team.atCall(Here.now());
            return;
        }
        this.rests(State.CALL);
    }

    public void resume(final Here here) {
        if (this.team != null) {
            this.team.afterCall(here);
            return;
        }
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
                    weft.engine.Nap.untilWoken(this);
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
        return this.entities != null ? this.entities : this.level.weft$entityTickList();
    }

    /** Entities that players may see. */
    public ReferenceList<Entity> tracked() {
        return this.tracked != null ? this.tracked : ((ServerEntityLookup)this.level.moonrise$getEntityLookup()).trackerEntities;
    }

    /** Entities that are loaded and visible, whether they tick or not. */
    int entityCount() {
        return this.tracked().size();
    }

    /** Block entities that tick. */
    public List<TickingBlockEntity> tickers() {
        return this.tickers != null ? this.tickers.list() : this.level.blockEntityTickers;
    }

    /** Where these are and how far they reach. Only of an area with lists of its own, by whoever runs it, before {@link #tickBlockEntities}. */
    public weft.team.BlocksNear blocksNear(final boolean looksAgain) {
        return this.tickers.near(looksAgain);
    }

    public List<ServerPlayer> players() {
        return this.ownsLists() ? this.players : this.level.players();
    }

    public LevelTicks<Block> blockTicks() {
        return this.blockTicks != null ? this.blockTicks : (LevelTicks<Block>)this.level.getBlockTicks();
    }

    public LevelTicks<Fluid> fluidTicks() {
        return this.fluidTicks != null ? this.fluidTicks : (LevelTicks<Fluid>)this.level.getFluidTicks();
    }

    public ObjectLinkedOpenHashSet<BlockEventData> blockEvents() {
        return this.blockEvents != null ? this.blockEvents : this.level.weft$blockEvents();
    }

    /** Chunks with blocks or light that players have not been told about. */
    public Set<ChunkHolder> changedChunks() {
        return this.changedChunks != null ? this.changedChunks : this.level.getChunkSource().weft$changedChunks();
    }

    /** Chunks near players: random ticks and spawning. Null if the server does without such a table. */
    @Nullable
    public TickTable table() {
        return this.table != null ? this.table : this.level.weft$tickTable;
    }

    /** Null in the area that is a whole level: that has its state in {@code ServerLevel}. */
    @Nullable
    public AreaState areaState() {
        return this.caches;
    }

    public SpawnLoop spawnLoop() {
        if (this.spawnLoop == null) {
            this.spawnLoop = new SpawnLoop(this.level.getChunkSource().weft$spawnLoop(), this.table, () -> this.players, this::forEachPlayer);
        }
        return this.spawnLoop;
    }

    public ViewTracker view() {
        return this.view != null ? this.view : this.level.getChunkSource().chunkMap.weft$view;
    }

    public IdleScan idleScan() {
        return this.idleScan != null ? this.idleScan : this.level.getChunkSource().chunkMap.weft$idleScan;
    }

    public ChunkShare chunkShare() {
        return this.chunkShare != null ? this.chunkShare : this.level.getChunkSource().chunkMap.weft$chunkShare;
    }

    public void forEachPlayer(final TickTable.AroundVisitor visitor) {
        for (final ServerPlayer player : this.players) {
            this.level.moonrise$getNearbyPlayers().weft$visitAround(player, visitor);
        }
    }

    // ---- entities that come and go. Whoever runs the area, or the server thread

    public void startTicking(final Entity entity) {
        entity.weft$tickNumber = this.nextNumber();
        this.entities.add(entity);
    }

    /** Every entity that ticks, in order. */
    void eachTicking(final Consumer<Entity> consumer) {
        final IteratorSafeOrderedReferenceSet.Iterator<Entity> all = this.entities().weft$entities().iterator();
        try {
            while (all.hasNext()) {
                consumer.accept(all.next());
            }
        } finally {
            all.finishedIterating();
        }
    }

    /** For the area that is no land: entities whose chunk has become FULL after they were in it. */
    void waitForLand(final Consumer<Entity> place) {
        if (this.tracked.size() == 0 && this.entities.weft$entities().size() == 0) {
            return;
        }
        final LinkedHashSet<Entity> all = new LinkedHashSet<>();
        this.eachTicking(all::add);
        for (int i = 0; i < this.tracked.size(); ++i) {
            all.add(this.tracked.getUnchecked(i));
        }
        all.forEach(place);
    }

    /** From another area to this one, wherever it was in lists there. */
    void take(final Entity entity, final Area from) {
        if (from.entities.contains(entity)) {
            from.entities.remove(entity);
            this.entities.add(entity);
            this.unsorted = true;
            this.countFrom(from); // who comes after it gets a greater number, also if somebody has set the tick back
            this.level.weft$areas.disordered = true;
        }
        if (from.tracked.remove(entity)) {
            this.tracked.add(entity);
        }
        if (entity instanceof final Mob mob && this.caches.navigations != null) {
            this.caches.navigations.take(mob);
        }
    }

    /** Server thread. */
    TeamGain gain(final int threads) {
        if (this.gains == null || this.gains.length <= threads) {
            this.gains = this.gains == null ? new TeamGain[threads + 1] : java.util.Arrays.copyOf(this.gains, threads + 1);
        }
        if (this.gains[threads] == null) {
            this.gains[threads] = new TeamGain();
        }
        return this.gains[threads];
    }

    /** In the order in which they began to tick. Server thread at the front. */
    void sort() {
        if (this.unsorted) {
            this.unsorted = false;
            final ArrayList<Entity> all = new ArrayList<>();
            this.eachTicking(all::add);
            all.sort(Comparator.<Entity>comparingLong(entity -> entity.weft$tickNumber).thenComparingInt(Entity::getId));
            all.forEach(this.entities::remove);
            all.forEach(this.entities::add);
        }
    }

    @Override
    public String toString() {
        return (this.level == null ? "" : WorldUtil.getWorldName(this.level)) + "#" + this.id;
    }

    // ---- the order of the connections, which hardly ever changes

    /** The players of the list as they were when they were sorted last, and the same in the order of their connections. */
    private ServerPlayer[] sortedPlayers = NOBODY;
    private ServerPlayer[] sortedInOrder = NOBODY;
    private static final ServerPlayer[] NOBODY = {};

    /** The players of this list in the order of their connections in the last tick, or null if these are others. Somebody can have another connection since, so it has to be checked. */
    @Nullable
    ServerPlayer[] inOrder(final List<ServerPlayer> players) {
        final ServerPlayer[] before = this.sortedPlayers;
        final int size = players.size();
        if (before.length != size) {
            this.forgetOrder();
            return null;
        }
        for (int i = 0; i < size; ++i) {
            if (before[i] != players.get(i)) {
                this.forgetOrder();
                return null;
            }
        }
        return this.sortedInOrder;
    }

    /** Others are here now, or nobody: who has left the server must not be kept by this. */
    void forgetOrder() {
        if (this.sortedPlayers.length != 0) {
            this.sortedPlayers = NOBODY;
            this.sortedInOrder = NOBODY;
        }
    }

    /** {@link #connections} are sorted, and all players of the list are in it. */
    void keepOrder(final List<ServerPlayer> players) {
        this.sortedPlayers = players.toArray(ServerPlayer[]::new);
        this.sortedInOrder = new ServerPlayer[this.connections.size()];
        for (int i = 0; i < this.sortedInOrder.length; ++i) {
            this.sortedInOrder[i] = ((net.minecraft.server.network.ServerGamePacketListenerImpl)this.connections.get(i).getPacketListener()).player;
        }
    }
}
