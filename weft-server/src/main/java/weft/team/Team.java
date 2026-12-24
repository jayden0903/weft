package weft.team;

import ca.spottedleaf.moonrise.common.list.IteratorSafeOrderedReferenceSet;
import com.mojang.logging.LogUtils;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import weft.Switch;
import weft.area.Area;
import weft.area.Areas;
import weft.area.Cause;
import weft.area.Crew;
import weft.area.Here;
import weft.area.Watcher;
import weft.area.Work;
import weft.lane.Lane;
import weft.lane.PluginChannels;
import weft.net.Tape;
import weft.state.AreaState;
import weft.state.Shared;
import weft.state.TurnState;
import weft.turn.Turns;

/**
 * Several threads run the turns of the entities of one area. Two turns that can touch each other keep the order of the list, see {@link Plan}; all
 * others run whenever a thread has time. The result is that of the list, whatever the threads do.
 *
 * <p><b>What the plan did not know.</b> Before a turn writes another entity it {@link #hold holds} it until it is over, planned or not. If another turn has it, that one
 * comes first: this turn waits for its end, or goes on if the other one stands still until then anyway. A turn that has not begun is never waited for and never run in
 * between. So a hole in the plan can change the order of two turns, it can not mix them. For looks and searches the same without holding.</p>
 *
 * <p><b>The write right.</b> There is one for each area. A turn takes it before it writes something that is not an entity: blocks, lists, scheduled ticks. It has it until
 * it is over. A turn that stands never has it, so whoever has it goes on.</p>
 *
 * <p><b>Calls.</b> While a listener runs, nobody else does: {@link #stop} waits until every member is between two turns or stands at a call itself.</p>
 *
 * <ul>
 * <li>{@code -Dweft.team=true}, together with {@code weft.areas} and with at least one {@code weft.threads}. Off is Paper's loop</li>
 * <li>{@code -Dweft.team.check=true} compares everything that a turn touches with the plan and counts what was missing in it</li>
 * <li>{@code -Dweft.team.order=list} or {@code shuffle}: one thread runs the turns in the order of the list, or in any order that the plan allows</li>
 * <li>{@code -Dweft.team.ids=true} ids of new entities depend on the turn, to compare two runs</li>
 * <li>{@code -Dweft.team.log=n} writes the counters to the log after every n passes</li>
 * </ul>
 */
public final class Team implements Watcher {

    private static final Logger LOGGER = LogUtils.getLogger();

    public static final Switch SWITCH = Switch.of("team", false);
    private static final boolean ENABLED = SWITCH.enabled() && Areas.ENABLED;
    private static final boolean CHECK = Boolean.getBoolean("weft.team.check");
    private static final String ORDER = System.getProperty("weft.team.order", "");
    /** One thread runs the turns, only to look at the plan. */
    static final boolean ALONE = CHECK && Crew.THREADS == 0 || !ORDER.isEmpty();
    /** Every area that is big enough gets a team, whatever it costs: for tests. */
    public static final boolean ALWAYS = ENABLED && (!ORDER.isEmpty() || Boolean.getBoolean("weft.team.always"));
    static final boolean IDS = ENABLED && Boolean.getBoolean("weft.team.ids");
    @Nullable
    private static final String WRITE_KNOWN = System.getProperty("weft.team.writeKnown");
    private static final int LOG = Integer.getInteger("weft.team.log", 0);
    /** Measures every turn and works out how fast several threads could be. Only for one thread. */
    private static final boolean SIMULATE = Boolean.getBoolean("weft.team.simulate");
    private static final int[] SIMULATED = {1, 2, 4, 6, 8, 16};
    /** Fewer entities are not worth it. */
    private static final int LEAST = Integer.getInteger("weft.team.least", 64);

    private static final int STRIP = 32;
    private static final int BATCH = 8;
    private static final int IDS_OF_A_TURN = 32;
    private static final int TICKS_OF_A_TURN = 256;
    /** More fences than one in so many turns, and one thread is faster. */
    private static final int TURNS_FOR_A_FENCE = 100;
    /** A place where more than one in so many turns has written somebody that was not in its plan is run by one thread. */
    private static final int TURNS_FOR_A_CONTACT = 1000;
    private static final int WINDOW = 400;
    private static final int PENALTY = 12_000;

    private static final long PATIENCE_NANOS = 20_000_000_000L;

    private static final VarHandle HOLDER;
    private static final VarHandle RIGHT;

    static {
        try {
            HOLDER = MethodHandles.lookup().findVarHandle(Entity.class, "weft$holder", Object.class);
            RIGHT = MethodHandles.lookup().findVarHandle(Team.class, "right", Member.class);
        } catch (final ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    // numbers that all members write, each in a cache line of its own
    private static final int LINE = 32;
    private static final int NEXT = LINE;          // of the steps of the plan
    private static final int DONE = 5 * LINE;
    private static final int SCAN = 9 * LINE;
    private static final int FINISHED = 10 * LINE;
    private static final int RING_HEAD = 11 * LINE;
    private static final int RING_TAIL = 12 * LINE;
    private static final int LEADERS = 13 * LINE;  // for each member
    private static final VarHandle INTS = Plan.INTS;

    private static final Team TEAM = new Team();
    private static boolean running;
    private static int passes;

    // ---- the pass. Written by the main thread before it is published
    private final Plan plan = new Plan();
    private Area area;
    private ServerLevel level;
    private AreaState areaState;
    private Round round;
    private int size;
    private int count;
    private long seed;
    private int firstId;
    private long firstScheduled;

    private int[] shared = new int[LINE];
    private int[] ring = {};
    /** So many fences are behind us. */
    private volatile int segment;
    /** Nobody but the main thread runs, and it may write everything. Written by the main thread only. */
    private volatile boolean stopped;
    @Nullable
    private volatile Throwable failure;
    /** Who may write what is not an entity. */
    @SuppressWarnings("unused")
    @Nullable
    private volatile Member right;
    private final Object standing = new Object();

    /** Blocks that have changed in this pass, for the caches of the other members. */
    private long[] changes = new long[64];
    private volatile int changed;
    /** Navigations that may need another path, by the place of the turn. */
    private record PathChange(int place, BlockPos pos) {
    }
    private final List<PathChange> pathChanges = new ArrayList<>();

    private final SplittableRandom shuffle = new SplittableRandom(Long.getLong("weft.team.seed", 1L));
    private final Map<String, Integer> holes = new HashMap<>();
    private boolean begun;
    private int logged;
    private static final int SUMS = 6;
    private static final int MOST_COUNTED = 16;
    /** For each kind of round and number of threads: passes, turns, time on the clock and over all threads the plan, the turns, idle. */
    private final long[][][] sumsOf = new long[2][MOST_COUNTED + 1][SUMS];
    private final long[] sumsBefore = new long[SUMS];
    private int[] turnNanos = {};
    private final long[] simulated = new long[SIMULATED.length];
    private long passNanos;
    private long fencesSeen;
    private int windowPasses;
    private long windowTurns;
    private long windowContacts;

    private Team() {
    }

    static int passes() {
        return passes;
    }

    // ---- for the server

    /** Whether several threads run the turns of a level right now. */
    public static boolean isRunning() {
        return ENABLED && running;
    }

    /** Whether the server has to start the {@link Crew}. */
    public static boolean needsCrew() {
        return ENABLED && ORDER.isEmpty();
    }

    /**
     * What orders entities that come into a list: those of later turns behind those of earlier ones, whoever was faster. Outside of a pass it only grows from pass to pass, so
     * then the list keeps the order in which they came.
     */
    public static long orderKey() {
        if (!ENABLED) {
            return 0L;
        }
        if (!running) {
            return (long)passes * 2L + 2L << 32;
        }
        final Entity turn = Here.now().turn.entity;
        return (long)passes * 2L + 1L << 32 | (turn == null ? Integer.MAX_VALUE : turn.weft$turnPlace);
    }

    /** The id for an entity that is made in a turn, or 0 if it gets the next one. */
    public static int nextEntityId() {
        if (!IDS || !running) {
            return 0;
        }
        final Here here = Here.orNull();
        if (here == null || here.turn.entity == null) {
            return 0;
        }
        final Member member = here.turn.member;
        if (member == null) {
            return 0;
        }
        if (++member.born > IDS_OF_A_TURN) {
            LOGGER.error("[weft-team] A turn makes more than {} entities, the ids are not the same in another run", IDS_OF_A_TURN);
        }
        return TEAM.firstId + member.place * IDS_OF_A_TURN + member.born;
    }

    /** The random numbers for what somebody drops, or null for those of the level: only to compare two runs, there the order of two deaths in different places must not matter. */
    @Nullable
    public static net.minecraft.util.RandomSource lootRandom() {
        return IDS && running ? weft.turn.Turn.currentRandom() : null;
    }

    /** The number that orders scheduled ticks of the same moment, or -1 if it is the next one. */
    public static long nextSubTick() {
        final Member member = isRunning() ? Here.now().turn.member : null;
        if (member == null) {
            return -1L;
        }
        return TEAM.firstScheduled + (long)member.place * TICKS_OF_A_TURN + Math.min(member.scheduled++, TICKS_OF_A_TURN - 1);
    }

    /** A block was written. Every member has path types of its own. */
    public static void blockChanged(final ServerLevel level, final BlockPos pos) {
        TEAM.blockChangedNow(level, pos);
    }

    private void blockChangedNow(final ServerLevel level, final BlockPos pos) {
        level.getPathTypeCache().invalidate(pos);
        synchronized (this.pathChanges) {
            final int count = this.changed;
            if (count == this.changes.length) {
                this.changes = Arrays.copyOf(this.changes, count * 2);
            }
            this.changes[count] = pos.asLong();
            this.changed = count + 1;
        }
    }

    /** Paths that lead through this block are looked for again when the pass is over: the mobs can be in the middle of their turns. */
    public static void pathsChange(final BlockPos pos) {
        final Entity turn = Here.now().turn.entity;
        synchronized (TEAM.pathChanges) {
            TEAM.pathChanges.add(new PathChange(turn == null ? Integer.MAX_VALUE : turn.weft$turnPlace, pos.immutable()));
        }
    }

    // ---- the main thread

    /**
     * The turns of an area, by several threads if that is allowed and worth it. Main thread, which runs the area.
     *
     * @return false if nobody ran, and the caller has to
     */
    public static boolean run(final Here here, final Area area) {
        if (!isWorthwhile()) {
            return false;
        }
        final IteratorSafeOrderedReferenceSet<Entity> list = area.entities().weft$entities();
        if (list.weft$end() < LEAST && !ALONE) {
            ++passes;
            return false;
        }
        return run(here, area, new Round.Entities(area, list));
    }

    /** Whether there is enough in the area for a team, if it is dear enough. */
    public static boolean isFor(final Area area) {
        return isWorthwhile() && area.teamRestsUntil - passes <= 0 && (ALONE || area.entities().weft$entities().weft$end() >= LEAST || area.connections.size() >= PlayerTurns.LEAST);
    }

    /** The entities have their turns soon: wakes the threads, which takes longer than a thread needs for its first turns. */
    public static void soon(final Area area) {
        if (isWorthwhile() && !ALONE && area.entities().weft$entities().weft$end() >= LEAST && area.teamRestsUntil - passes <= 0) {
            Crew.hold();
        }
    }

    static boolean run(final Here here, final Area area, final Round round) {
        if (area.teamRestsUntil - passes > 0) {
            ++passes;
            return false;
        }
        if (round.size() == 0) {
            return true;
        }
        TEAM.pass(here, area, round);
        return true;
    }

    public static boolean isWorthwhile() {
        return ENABLED && SWITCH.on() && (ALONE || Crew.parallelism() != 1) && !running;
    }

    static boolean isRunningPlayers() {
        return ENABLED && running && TEAM.round.isOfPlayers() && Here.now().turn.member != null;
    }

    /**
     * For something so rare and so far-reaching that nobody has looked at what it touches: a death of a player, a journey to another world. The main thread does it while all others
     * rest. Without a team it just runs.
     */
    public static void alone(final Runnable task) {
        if (!isRunning()) {
            task.run();
            return;
        }
        final Here here = Here.now();
        if (here.ofAreaThread) {
            Lane.call(here, task);
        } else {
            TEAM.beforeListeners(here);
            task.run();
        }
    }

    private void pass(final Here here, final Area area, final Round round) {
        final IteratorSafeOrderedReferenceSet<Entity> list = area.entities().weft$entities();
        final int listEnd = list.weft$end();
        final long start = System.nanoTime();
        if (!this.begun) {
            this.begun = true;
            Kind.learnKnown();
        }
        this.area = area;
        this.level = area.level;
        this.round = round;
        this.count = ALONE ? 1 : Crew.parallelism();
        this.size = round.size();
        this.prepare();
        final boolean alone = !Shared.isShared();
        this.areaState = area.areaState() != null ? area.areaState() : this.stateOf(area.level);
        if (alone) {
            Shared.begin(List.of(area.level));
        }
        final TurnState own = TurnState.now();
        final AreaState before = own.area;
        own.area = this.areaState;
        area.level.weft$playerSlots(null); // everybody uses the same, so it has to be there
        final Watcher watch = area.watch;
        final Work work = new Pass(this);
        ++passes;
        list.createRawIterator();
        area.watch = this;
        area.team = this;
        Areas.askInPass(true);
        this.seed = area.ownsLists() ? round.seed(area) : area.level.random.nextLong();
        final boolean ownRandom = Turns.haveOwnRandom();
        Turns.useOwnRandom(true);
        running = true;
        try {
            if (this.count > 1) {
                Crew.publish(work, this.count - 1);
            }
            ((Pass)work).take();
        } finally {
            ((Pass)work).closed = true;
            while (((Pass)work).inside.get() != 0) {
                Lane.between(here); // after a failure somebody can still wait for a call
                Thread.onSpinWait();
            }
            if (this.count > 1) {
                Crew.withdraw();
                if (!area.ownsLists()) { // else they stay awake until the last area is done
                    Crew.release();
                }
            }
            this.go();
            running = false;
            Turns.useOwnRandom(ownRandom);
            Areas.askInPass(false);
            area.team = null;
            area.watch = watch;
            // new ones are behind the last place, in the order in which they came. The order of the list is that of the turns that made them
            list.weft$sortFrom(listEnd, (first, second) -> Long.compare(first.weft$order, second.weft$order));
            area.numberFrom(listEnd);
            list.finishRawIterator();
            own.area = before;
            if (alone) {
                Shared.end();
            }
            this.tellCaches();
            PluginChannels.sendAll();
            this.end(System.nanoTime() - start);
        }
        final Throwable failure = this.failure;
        if (failure != null) {
            this.failure = null;
            this.plan.forget();
            this.ring = new int[0];
            throw Team.<RuntimeException>unchecked(failure);
        }
    }

    private void prepare() {
        this.plan.prepare(this.size, this.count, this.round.isOfPlayers());
        final int numbers = LEADERS + this.count * LINE;
        if (this.shared.length < numbers) {
            this.shared = new int[numbers];
        } else {
            for (int i = LINE; i < numbers; i += LINE) {
                this.shared[i] = 0;
            }
        }
        if (this.ring.length < this.size) {
            this.ring = new int[this.plan.entities.length];
            Arrays.fill(this.ring, -1);
        }
        this.segment = 0;
        this.stopped = false;
        this.changed = 0;
        for (final Member member : this.plan.members) {
            member.seenChanges = 0;
        }
        if (IDS) {
            this.firstId = Entity.weft$ids(0);
        }
        this.firstScheduled = this.area.subTicks(0L);
    }

    private AreaState stateOf(final ServerLevel level) {
        if (Shared.isShared() && TurnState.now().area != null) {
            return TurnState.now().area;
        }
        if (level.weft$areaAt == null) {
            final AreaState whole = new AreaState(level, false);
            level.weft$areaStates.add(whole);
            level.weft$areaAt = (chunkX, chunkZ) -> whole;
        }
        return level.weft$areaStates.getFirst();
    }

    private void tellCaches() {
        for (int i = 0, count = this.changed; i < count; ++i) {
            this.level.weft$forgetPathTypes(BlockPos.of(this.changes[i]));
        }
        if (!this.pathChanges.isEmpty()) {
            this.pathChanges.sort((first, second) -> Integer.compare(first.place, second.place));
            for (final PathChange change : this.pathChanges) {
                this.level.weft$recomputePaths(change.pos);
            }
            this.pathChanges.clear();
        }
    }

    private void end(final long nanos) {
        this.passNanos += nanos;
        this.fencesSeen += this.plan.fenceCount;
        if (IDS) {
            Entity.weft$ids(this.size * IDS_OF_A_TURN);
        }
        this.area.subTicks((long)this.size * TICKS_OF_A_TURN);
        if (SIMULATE && this.failure == null) {
            for (int i = 0; i < SIMULATED.length; ++i) {
                this.simulated[i] += this.plan.simulate(SIMULATED[i], this.turnNanos);
            }
        }
        this.plan.release();
        long contacts = 0L;
        for (final Member member : this.plan.members) {
            for (final Member.Learned learned : member.learned) {
                if (learned.type() == null) {
                    learned.kind().learnLinks(learned.state());
                } else {
                    learned.kind().learn(learned.state(), learned.type(), learned.range(), learned.high());
                }
            }
            member.learned.clear();
            contacts += member.contacts;
        }
        ++this.logged;
        if (LOG != 0 || weft.Weft.TIMINGS) {
            this.countPass(nanos);
        }
        if (!ALONE && !IDS && this.failure == null) {
            this.judge(contacts);
        }
        if (LOG != 0 && this.logged % LOG == 0) {
            if (WRITE_KNOWN != null) {
                Kind.writeKnown(WRITE_KNOWN);
            }
            for (final String line : this.report()) {
                LOGGER.info("[weft-team] {}", line);
            }
        }
    }

    /** Of all passes since the start: on the clock, and what all threads planned and ran in that time. Main thread, for {@link weft.Timings}. */
    public static long clockNanos;
    public static long workNanos;

    private void countPass(final long nanos) {
        final long[] sums = new long[SUMS];
        sums[0] = 1L;
        sums[1] = this.size;
        sums[2] = nanos;
        for (final Member member : this.plan.members) {
            sums[3] += member.planNanos;
            sums[4] += member.runNanos;
            sums[5] += member.idleNanos;
        }
        final long[] into = this.sumsOf[this.round.isOfPlayers() ? 1 : 0][Math.min(this.count, MOST_COUNTED)];
        for (int i = 0; i < SUMS; ++i) {
            into[i] += i < 3 ? sums[i] : sums[i] - this.sumsBefore[i];
        }
        clockNanos += nanos;
        workNanos += sums[3] - this.sumsBefore[3] + sums[4] - this.sumsBefore[4];
        System.arraycopy(sums, 0, this.sumsBefore, 0, SUMS);
    }

    /** One thread runs a place whose plans are not good, or where hardly anything can run at the same time. */
    private void judge(final long contacts) {
        String why = null;
        if (this.plan.fenceCount > 2 && this.plan.fenceCount * TURNS_FOR_A_FENCE > this.size) {
            why = this.plan.fenceCount + " of " + this.size + " turns have to run alone";
        }
        this.windowTurns += this.size;
        if (++this.windowPasses == WINDOW) {
            final long more = contacts - this.windowContacts;
            if (more * TURNS_FOR_A_CONTACT > this.windowTurns && passes > WINDOW * 2) {
                why = more + " contacts in " + this.windowTurns + " turns were not planned";
            }
            this.windowContacts = contacts;
            this.windowTurns = 0L;
            this.windowPasses = 0;
        }
        if (why != null) {
            this.area.teamRestsUntil = passes + PENALTY;
            LOGGER.info("[weft-team] {} runs on one thread for the next 10 minutes: {}", this.area, why);
        }
    }

    // ---- every member

    /** One pass, as work for the {@link Crew}. */
    private static final class Pass extends Work {

        private final Team team;
        private final AtomicInteger inside = new AtomicInteger();
        private volatile boolean closed;

        private Pass(final Team team) {
            this.team = team;
        }

        @Override
        protected void work() {
            if (this.closed) {
                return;
            }
            this.inside.getAndIncrement();
            try {
                if (!this.closed) {
                    this.take();
                }
            } finally {
                this.inside.getAndDecrement();
            }
        }

        private void take() {
            final int slot = Crew.slot();
            if (slot < this.team.count) {
                this.team.takePart(this.team.plan.members[slot]);
            }
        }
    }

    private void takePart(final Member member) {
        final Here here = Here.now();
        member.here = here;
        final TurnState state = TurnState.now();
        final Tape tape = here.turn.tape;
        if (here.ofAreaThread) {
            here.area = this.area;
            state.area = this.areaState;
            here.turn.tape = null; // all members write to one, so that who comes after another turn also sends after it
        }
        here.turn.member = member;
        try {
            this.runAll(member);
        } catch (final Throwable thrown) {
            synchronized (this.standing) {
                if (this.failure == null) {
                    this.failure = thrown;
                }
            }
        } finally {
            member.state = Member.REST;
            here.turn.member = null;
            here.turn.tape = tape;
            if (here.ofAreaThread) {
                here.area = null;
                state.area = null;
            }
        }
    }

    private void runAll(final Member member) throws Throwable {
        final long start = System.nanoTime();
        final int strips = this.size + 2 * STRIP - 1 >> 6;
        final Plan plan = this.plan;
        for (int item; (item = this.take(0, strips)) >= 0; ) {
            plan.enter(this.round, item << 6, Math.min(this.size, item + 1 << 6), member);
            this.done(0);
        }
        if (!this.await(0, strips)) return;
        for (int item; (item = this.take(1, 1)) >= 0; ) {
            plan.endEntering();
            this.done(1);
        }
        if (!this.await(1, 1)) return;
        for (int item; (item = this.take(2, strips)) >= 0; ) {
            plan.use(item << 6, Math.min(this.size, item + 1 << 6), member);
            this.done(2);
        }
        if (!this.await(2, strips)) return;
        for (int item; (item = this.take(3, this.count)) >= 0; ) {
            plan.link(plan.members[item], member);
            this.done(3);
        }
        if (!this.await(3, this.count)) return;
        member.usesMade += member.uses;
        member.edgesMade += member.follows;
        final long planned = System.nanoTime();
        member.planNanos += planned - start;
        final long idle = member.idleNanos;
        if (SIMULATE) {
            plan.waitsBefore = Arrays.copyOf(plan.waits, this.size);
            this.turnNanos = new int[this.size];
        }

        for (int segment = 0, from = 0; segment <= plan.fenceCount && this.failure == null; ++segment) {
            final int to = segment < plan.fenceCount ? plan.fences[segment] : this.size;
            if (!ORDER.isEmpty() || ALONE) {
                this.runAlone(from, to, member);
            } else {
                this.runTogether(to, member);
            }
            from = to + 1;
            if (segment < plan.fenceCount) {
                this.fence(segment, member);
            }
        }
        member.runNanos += System.nanoTime() - planned - (member.idleNanos - idle);
    }

    /** The next piece of a step of the plan, or -1. */
    private int take(final int step, final int pieces) {
        if ((int)INTS.getOpaque(this.shared, NEXT + step * LINE) >= pieces || this.failure != null) {
            return -1;
        }
        final int piece = (int)INTS.getAndAdd(this.shared, NEXT + step * LINE, 1);
        return piece < pieces ? piece : -1;
    }

    private void done(final int step) {
        INTS.getAndAdd(this.shared, DONE + step * LINE, 1);
    }

    private boolean await(final int step, final int pieces) {
        while ((int)INTS.getAcquire(this.shared, DONE + step * LINE) < pieces) {
            if (this.failure != null) {
                return false;
            }
            Thread.onSpinWait();
        }
        return true;
    }

    /** A turn that has to be alone: by the main thread, when all before it are done. */
    private void fence(final int segment, final Member member) throws Throwable {
        if (member.slot == 0) {
            final int place = this.plan.fences[segment];
            this.turn(place, member);
            this.plan.begun[place] = 1;
            for (int node = this.plan.followers[place]; node != -1; node = this.plan.nextFollower(node)) {
                INTS.getAndAdd(this.plan.waits, this.plan.followerTurn(node), -1);
            }
            INTS.setRelease(this.shared, SCAN, place + 1);
            INTS.getAndAdd(this.shared, FINISHED, 1 + member.finished);
            member.finished = 0;
            this.segment = segment + 1;
            return;
        }
        while (this.segment <= segment && this.failure == null) {
            Thread.onSpinWait();
        }
    }

    // ---- the turns, on several threads

    private void runTogether(final int to, final Member member) throws Throwable {
        final Plan plan = this.plan;
        final int[] shared = this.shared;
        final boolean whole = plan.fenceCount == 0;
        int leadersOf = member.slot;
        int left = whole ? this.count : 0; // members whose leaders have not been looked at
        for (;;) {
            int turn = this.pollRing();
            while (turn < 0 && left > 0) { // whoever holds up others comes first
                final Member.Ints leaders = plan.members[leadersOf].leaders;
                final int cursor = LEADERS + leadersOf * LINE;
                final int index = (int)INTS.getOpaque(shared, cursor) < leaders.size ? (int)INTS.getAndAdd(shared, cursor, 1) : leaders.size;
                if (index >= leaders.size) {
                    leadersOf = leadersOf + 1 == this.count ? 0 : leadersOf + 1;
                    --left;
                } else if (this.isFree(leaders.values[index])) {
                    turn = leaders.values[index];
                }
            }
            if (turn >= 0) {
                this.chain(turn, member);
                continue;
            }
            final int from = (int)INTS.getOpaque(shared, SCAN);
            if (from < to) {
                final int end = Math.min(to, from + STRIP);
                if (INTS.compareAndSet(shared, SCAN, from, end)) {
                    this.strip(from, end, member);
                }
                continue;
            }
            if (member.finished != 0) {
                INTS.getAndAdd(shared, FINISHED, member.finished);
                member.finished = 0;
            }
            if (!this.idle(to, member)) {
                return;
            }
        }
    }

    /** Nothing to do right now. False if the turns are over. */
    private boolean idle(final int to, final Member member) {
        final long start = System.nanoTime();
        member.state = Member.REST;
        try {
            for (int tries = 1; ; ++tries) {
                if ((tries & 0xFFFF) == 0 && System.nanoTime() - start > PATIENCE_NANOS && this.isEverybodyIdle()) {
                    throw new IllegalStateException(this.describeEnd(to));
                }
                if ((int)INTS.getAcquire(this.shared, FINISHED) >= to || this.failure != null) {
                    return false;
                }
                if ((int)INTS.getOpaque(this.shared, RING_HEAD) < (int)INTS.getOpaque(this.shared, RING_TAIL)) {
                    return true;
                }
                if (member.slot == 0) {
                    Lane.between(member.here);
                }
                Thread.onSpinWait();
            }
        } finally {
            member.idleNanos += System.nanoTime() - start;
        }
    }

    private boolean isEverybodyIdle() {
        for (int i = 0; i < this.count; ++i) {
            if (this.plan.members[i].state != Member.REST) {
                return false;
            }
        }
        return true;
    }

    private String describeEnd(final int to) {
        final StringBuilder line = new StringBuilder("Turns are missing: ").append(INTS.getAcquire(this.shared, FINISHED)).append(" of ").append(to).append(" are done, segment ").append(this.segment)
            .append(" of ").append(this.plan.fenceCount).append(". Not begun:");
        for (int i = 0, left = 20; i < to && left > 0; ++i) {
            if (this.plan.begun[i] == 0) {
                line.append(' ').append(i).append(" (waits for ").append(this.plan.waits[i]).append(')');
                --left;
            }
        }
        return line.toString();
    }

    private int pollRing() {
        for (;;) {
            final int head = (int)INTS.getAcquire(this.shared, RING_HEAD);
            if (head >= (int)INTS.getAcquire(this.shared, RING_TAIL)) {
                return -1;
            }
            final int turn = (int)INTS.getAcquire(this.ring, head);
            if (turn < 0) {
                return -1; // somebody is about to write it
            }
            if (INTS.compareAndSet(this.shared, RING_HEAD, head, head + 1)) {
                this.ring[head] = -1;
                return turn;
            }
        }
    }

    /** Takes a turn that waits for nobody and that nobody has taken. */
    private boolean isFree(final int turn) {
        final Plan plan = this.plan;
        return (int)INTS.getAcquire(plan.waits, turn) == 0 && (int)INTS.getOpaque(plan.begun, turn) == 0 && INTS.compareAndSet(plan.begun, turn, 0, 1);
    }

    private void strip(final int from, final int end, final Member member) throws Throwable {
        for (int batch = from; batch < end; batch += BATCH) {
            final int next = Math.min(end, batch + BATCH);
            this.round.readAhead(batch, next);
            for (int turn = batch; turn < next; ++turn) {
                if (this.isFree(turn)) {
                    this.chain(turn, member);
                }
            }
        }
    }

    /** A turn and one after the other that has only waited for it: what they need is still in the cache of this thread. */
    private void chain(final int first, final Member member) throws Throwable {
        final Plan plan = this.plan;
        // not what the caller thinks: a member that comes late can get a turn behind the next fence. That fence stays where it is until this turn is over
        final int segment = this.segment;
        final int to = segment < plan.fenceCount ? plan.fences[segment] : this.size;
        for (int turn = first; turn >= 0; ) {
            this.turn(turn, member);
            ++member.finished;
            int follower = -1;
            for (int node = plan.followers[turn]; node != -1; node = plan.nextFollower(node)) {
                final int other = plan.followerTurn(node);
                if ((int)INTS.getAndAdd(plan.waits, other, -1) == 1 && other < to && this.isFree(other)) {
                    if (follower < 0) {
                        follower = other;
                    } else {
                        final int place = (int)INTS.getAndAdd(this.shared, RING_TAIL, 1);
                        INTS.setRelease(this.ring, place, Math.max(follower, other));
                        follower = Math.min(follower, other);
                    }
                }
            }
            turn = follower;
        }
    }

    // ---- the turns, on one thread

    private void runAlone(final int from, final int to, final Member member) throws Throwable {
        final Plan plan = this.plan;
        if (!ORDER.equals("shuffle")) {
            for (int turn = from; turn < to; ++turn) {
                this.turn(turn, member);
                plan.begun[turn] = 1;
            }
            return;
        }
        final Member.Ints ready = new Member.Ints();
        for (int turn = from; turn < to; ++turn) {
            if (plan.waits[turn] == 0) {
                ready.add(turn);
            }
        }
        int ran = 0;
        while (ready.size > 0) {
            final int index = this.shuffle.nextInt(ready.size);
            final int turn = ready.values[index];
            ready.values[index] = ready.values[--ready.size];
            this.turn(turn, member);
            plan.begun[turn] = 1;
            ++ran;
            for (int node = plan.followers[turn]; node != -1; node = plan.nextFollower(node)) {
                final int other = plan.followerTurn(node);
                if (--plan.waits[other] == 0 && other < to) {
                    ready.add(other);
                }
            }
        }
        if (ran != to - from) {
            throw new IllegalStateException(to - from - ran + " turns have never begun");
        }
    }

    // ---- one turn

    private void turn(final int place, final Member member) throws Throwable {
        final Entity entity = this.round.at(place);
        final Here here = member.here;
        if (member.slot == 0) {
            Lane.between(here);
            if (this.plan.kinds[place] != null && this.plan.kinds[place].fence) {
                this.stop(); // nobody else has a turn, but this one may touch everything without asking
            }
        } else {
            here.stamp -= Here.STAMPS;
        }
        if (entity == null) {
            return; // it was there when the pass began
        }
        final long start = SIMULATE ? System.nanoTime() : 0L;
        this.begin(place, entity, member);
        here.turn.begin(entity, this.seed);
        try {
            this.round.turn(entity);
        } finally {
            here.turn.end();
            this.end(member);
        }
        if (SIMULATE) {
            this.turnNanos[place] = (int)(System.nanoTime() - start);
        }
    }

    private void begin(final int place, final Entity entity, final Member member) {
        if (member.state != Member.RUN || this.stopped) {
            this.goOn(member);
        }
        ++member.ran;
        member.place = place;
        member.born = member.scheduled = 0;
        final Kind kind = member.kind = this.plan.kinds[place];
        member.turnState = this.plan.states[place];
        if (member.seenChanges != this.changed) {
            this.catchUp(member);
        }
        final AABB box = member.box = entity.getBoundingBox();
        final Vec3 way = entity.getDeltaMovement();
        final double x = kind.reach + Math.abs(way.x);
        final double y = kind.reach + Math.abs(way.y);
        final double z = kind.reach + Math.abs(way.z);
        member.nearMinX = box.minX - x;
        member.nearMinY = box.minY - y;
        member.nearMinZ = box.minZ - z;
        member.nearMaxX = box.maxX + x;
        member.nearMaxY = box.maxY + y;
        member.nearMaxZ = box.maxZ + z;
        member.entity = entity;
        this.hold(member, entity);
        if (entity.isVehicle()) {
            for (final Entity rider : entity.getIndirectPassengers()) {
                this.hold(member, rider);
            }
        }
    }

    private void end(final Member member) {
        for (int i = member.heldCount - 1; i >= 0; --i) {
            HOLDER.setRelease(member.held[i], (Object)member.heldBefore[i]);
            member.held[i] = null;
            member.heldBefore[i] = null;
        }
        member.heldCount = 0;
        if (member.hasRight) {
            member.hasRight = false;
            this.right = null;
        }
        member.entity = null;
        ++member.turns;
    }

    /** Between two turns. Whoever stops the others writes that first and looks at the state then, a member the other way round. */
    private void goOn(final Member member) {
        for (;;) {
            member.state = Member.RUN;
            if (!this.stopped || member.slot == 0) {
                return;
            }
            member.state = Member.REST;
            for (int i = 0; this.stopped; ++i) {
                if (i < 2_000) {
                    Thread.onSpinWait();
                } else {
                    LockSupport.parkNanos(this, 50_000L);
                }
            }
        }
    }

    private void catchUp(final Member member) {
        final int changed = this.changed;
        final long[] changes = this.changes;
        for (int i = member.seenChanges; i < changed; ++i) {
            this.level.getPathTypeCache().invalidate(BlockPos.of(changes[i]));
        }
        member.seenChanges = changed;
    }

    // ---- calls

    /** Main thread, between two turns or at an event of its own: returns when nobody else runs. It stays so until {@link #go}. */
    private void stop() {
        if (this.stopped) {
            return;
        }
        this.stopped = true;
        for (int i = 1; i < this.count; ++i) {
            final Member member = this.plan.members[i];
            for (int tries = 0; member.state == Member.RUN || member.state == Member.WAIT; ++tries) {
                if ((tries & 1023) == 1023) {
                    Thread.yield();
                } else {
                    Thread.onSpinWait();
                }
            }
        }
    }

    /** The lane turn is over. */
    public void go() {
        if (this.stopped) {
            this.stopped = false;
        }
    }

    /** The main thread is between two turns, or a call is over. */
    public static void over() {
        if (isRunning()) {
            TEAM.go();
        }
    }

    public boolean isStopped() {
        return this.stopped;
    }

    /** The main thread does something for a member that stands at a call, or for itself between two turns. */
    public void beforeCall() {
        this.stop();
    }

    /** Main thread: listeners are about to run in its own turn. */
    public void beforeListeners(final Here here) {
        final Member member = here.turn.member;
        if (this.stopped || member == null || member.here != here || member.entity == null) {
            return;
        }
        ++member.calls;
        final boolean hadRight = member.hasRight;
        if (hadRight) {
            this.giveRight(member);
        }
        member.state = Member.CALL; // whoever waits for this turn goes on
        this.stop();
        member.state = Member.RUN;
        if (hadRight) {
            this.takeRight(member);
        }
    }

    /** An area thread stands in the middle of its turn, until {@link #afterCall}. */
    public void atCall(final Here here) {
        final Member member = here.turn.member;
        ++member.calls;
        member.hadRight = member.hasRight;
        if (member.hasRight) {
            this.giveRight(member);
        }
        member.state = Member.CALL;
    }

    /** Main thread, while everybody rests: this one goes on, so nobody may touch what it has any more. */
    public void returned(final Here here) {
        here.turn.member.state = Member.RUN;
    }

    public void afterCall(final Here here) {
        final Member member = here.turn.member;
        member.state = Member.RUN;
        if (member.hadRight) {
            this.takeRight(member);
        }
    }

    // ---- the write right

    private void takeRight(final Member member) {
        if (member.hasRight) {
            return;
        }
        ++member.rights;
        if (!RIGHT.compareAndSet(this, (Member)null, member)) {
            ++member.rightWaits;
            final long start = System.nanoTime();
            for (int tries = 0; this.right != null || !RIGHT.compareAndSet(this, (Member)null, member); ++tries) {
                pause(tries, start, member);
            }
            member.waitNanos += System.nanoTime() - start;
        }
        member.hasRight = true;
    }

    /** One round of waiting for another turn. */
    private void pause(final int tries, final long start, final Member member) {
        if ((tries & 4095) != 4095) {
            Thread.onSpinWait();
            return;
        }
        Thread.yield();
        if (System.nanoTime() - start > PATIENCE_NANOS) {
            // somebody holds a lock that the one it waits for wants, or an endless turn. Without the server thread nothing would go on
            LOGGER.error("[weft-team] {} waits for {} s, the write right is with {}", member, PATIENCE_NANOS / 1_000_000_000L, this.right);
            throw new IllegalStateException("A turn of a team waits forever: " + member);
        }
    }

    private void giveRight(final Member member) {
        member.hasRight = false;
        this.right = null;
    }

    // ---- other entities

    /** Until the turn is over nobody else writes this entity. */
    private void hold(final Member member, final Entity entity) {
        Member before;
        for (;;) {
            before = (Member)HOLDER.compareAndExchange(entity, (Object)null, (Object)member);
            if (before == null) {
                break;
            } else if (before == member) {
                return;
            }
            if (!this.awaitEnd(member, before) && HOLDER.compareAndSet(entity, (Object)before, (Object)member)) {
                break; // it stands until this turn is over
            }
        }
        final int count = member.heldCount;
        if (count == member.held.length) {
            member.held = Arrays.copyOf(member.held, count * 2);
            member.heldBefore = Arrays.copyOf(member.heldBefore, count * 2);
        }
        member.held[count] = entity;
        member.heldBefore[count] = before;
        ++member.heldCount;
    }

    /** @return false if the turn of the other one does not go on before that of this one is over */
    private boolean awaitEnd(final Member member, final Member other) {
        final int turn = other.turns;
        if (other.entity == null) {
            return true;
        }
        synchronized (this.standing) {
            for (Member next = other; next != null; next = next.waitsFor) {
                if (next == member) {
                    return false;
                }
            }
            member.waitsFor = other;
        }
        final long start = System.nanoTime();
        ++member.waits;
        final boolean hadRight = member.hasRight;
        if (hadRight) {
            this.giveRight(member);
        }
        member.state = Member.WAIT;
        boolean ended;
        for (int tries = 0; !(ended = other.turns != turn) && other.state != Member.CALL; ++tries) {
            pause(tries, start, member);
        }
        synchronized (this.standing) {
            member.waitsFor = null;
        }
        member.state = Member.RUN;
        member.waitNanos += System.nanoTime() - start;
        if (hadRight) {
            this.takeRight(member);
        }
        return ended;
    }

    // ---- what the gates say

    /** The member whose turn this is, or null if there is nothing to ask: between two turns, and while nobody else runs. */
    @Nullable
    private Member turnOf(final Here here) {
        return here.turn.entity == null || this.stopped && !here.ofAreaThread ? null : here.turn.member;
    }

    @Override
    public void outside(final Here here, final Cause cause, @Nullable final BlockPos pos) {
        switch (cause) {
            case BLOCK_WRITE, BLOCK_ENTITY, SCHEDULED_TICK, BLOCK_EVENT, GAME_EVENT, EXPLOSION, ENTITY_LISTS, POI, RAID, LEDGER, INDEX, SCOREBOARD, LOOT, FLUID_SHAPE, EXCEPTION, OTHER -> {
                final Member member = this.turnOf(here);
                if (member != null) {
                    this.takeRight(member);
                }
            }
            case OTHER_ENTITY, DAMAGE, REMOVAL, RIDING, LEASH, TELEPORT, GOSSIP, GOALS, ATTRIBUTE, EFFECT, EQUIPMENT, TAG, ITEM, TOUCHED -> { // whoever got the object is known by writes()
            }
            case WAKE_UP, CHUNK, MAP, NEW_ENTITY -> { // has a lock of its own
            }
        }
    }

    @Override
    public void changesLists(final Here here, final Entity entity) {
        final Member member = this.turnOf(here);
        if (member != null) {
            this.takeRight(member);
            if (entity != member.entity && this.plan.placeOf(entity) < 0 && HOLDER.getOpaque(entity) == null) {
                this.hold(member, entity); // it is new: others find it from now on, but this turn is not done with it
            }
        }
    }

    /** Somebody who came into the world in this pass has no place in the plan. What counts is the turn that made it. */
    private void newborn(final Member member, final Entity entity) {
        final long order = entity.weft$order;
        if (order >>> 32 != (long)passes * 2L + 1L) {
            return;
        }
        final int parent = (int)order;
        if (parent >= this.size || parent == member.place || this.plan.knows(member.place, parent)) {
            return;
        }
        ++member.newborns;
        if (parent > member.place) {
            ++member.contacts;
            ++member.swaps;
        }
        if (CHECK) {
            LOGGER.info("[weft-team] tick {}: {} {} touches {} {}, made in turn {}", net.minecraft.server.MinecraftServer.currentTick, member.kind.name(), member.place, entity.getClass().getSimpleName(),
                entity.getId(), parent);
        }
    }

    @Override
    public void writes(final Here here, final Entity entity, final Cause cause) {
        final Member member = this.turnOf(here);
        if (member == null || entity == member.entity || HOLDER.getOpaque(entity) == member) {
            return;
        }
        final int place = this.plan.placeOf(entity);
        if (place < 0) {
            this.newborn(member, entity);
        } else if (!this.plan.knows(member.place, place)) {
            this.contact(member, place, cause);
        }
        this.hold(member, entity);
    }

    private void contact(final Member member, final int place, final Object what) {
        ++member.contacts;
        if (this.isSwapped(member, place)) {
            ++member.swaps;
        }
        if (CHECK) {
            this.hole(member, "writes " + what + " of", place);
        }
    }

    /** Whether the other turn is on the wrong side of this one. */
    private boolean isSwapped(final Member member, final int place) {
        final boolean over = (int)INTS.getOpaque(this.plan.begun, place) != 0;
        return over != place < member.place;
    }

    private void hole(final Member member, final String what, final int place) {
        final String line = member.kind.name() + Kind.stateName(member.turnState) + " " + what + " " + this.plan.kinds[place].name();
        synchronized (this.holes) {
            this.holes.merge(line, 1, Integer::sum);
        }
    }

    @Override
    public void looksAt(final Here here, final Entity entity) {
        final Member member = this.turnOf(here);
        if (member == null || entity == member.entity || entity instanceof Player) {
            return;
        }
        final int place = this.plan.placeOf(entity);
        if (place < 0) {
            if (HOLDER.getAcquire(entity) instanceof final Member parent && parent != member) {
                this.awaitEnd(member, parent);
            }
            return;
        }
        if (this.plan.knows(member.place, place)) {
            return;
        }
        ++member.looks;
        if (CHECK) {
            this.hole(member, "looks at", place);
        }
        this.learn(member, null, 0.0, 0.0);
        if (HOLDER.getAcquire(entity) instanceof final Member other && other != member) {
            this.awaitEnd(member, other);
        }
    }

    /** For the next passes. Who rides ticks in the turn of its vehicle: it can have been any of them, and in the plan each has its own ranges. */
    private void learn(final Member member, @Nullable final Object type, final double range, final double high) {
        learn(member, member.kind, member.turnState, type, range, high);
        if (member.entity.isVehicle()) {
            for (final Entity rider : member.entity.getIndirectPassengers()) {
                if (rider instanceof Player) {
                    continue;
                }
                final Kind kind = Kind.of(rider);
                final int state = kind.stateOf(rider);
                learn(member, kind, state, type, range, high);
                learn(member, kind, Kind.otherTick(state), type, range, high); // it may have had its tick or not
            }
        }
    }

    private static void learn(final Member member, final Kind kind, final int state, @Nullable final Object type, final double range, final double high) {
        if (type != null || ((kind.links & kind.sees) & 1 << state) == 0) {
            member.learned.add(new Member.Learned(kind, state, type, range, high));
        }
    }

    @Override
    public void searches(final Here here, final Object type, final AABB box) {
        final Member member = this.turnOf(here);
        if (member != null && !member.isNear(box) && !Interests.isForPlayers(type)) {
            this.searchesFar(member, type, box);
        }
    }

    private void searchesFar(final Member member, final Object type, final AABB box) {
        final AABB own = member.box;
        final double range = Math.max(Math.max(own.minX - box.minX, box.maxX - own.maxX), Math.max(own.minZ - box.minZ, box.maxZ - own.maxZ));
        final double high = Math.max(own.minY - box.minY, box.maxY - own.maxY);
        final Kind kind = member.kind;
        final int state = member.turnState;
        final int interest = Interests.indexOf(type);
        if (interest < 0 || (kind.wants[state] & 1L << interest) == 0L || range > kind.range[state * Interests.MOST + interest] || high > kind.high[state * Interests.MOST + interest]) {
            ++member.wide;
            if (range <= 128.0) {
                this.learn(member, type, range, high);
            }
            for (int i = 0; i < this.count; ++i) {
                final Member other = this.plan.members[i];
                final Entity running = other.entity;
                if (other != member && running != null && Interests.covers(type, running) && running.getBoundingBox().intersects(box)) {
                    this.awaitEnd(member, other);
                }
            }
        }
        if (CHECK) {
            for (int place = 0; place < this.size; ++place) {
                final Entity other = this.plan.entities[place];
                if (other != null && place != member.place && !other.isRemoved() && Interests.covers(type, other) && other.getBoundingBox().intersects(box)
                    && !(other instanceof Player) && !this.plan.knows(member.place, place)) {
                    ++member.looks;
                    this.hole(member, "searches " + Interests.name(type) + " and finds", place);
                }
            }
        }
    }

    @Override
    public void asked(final Here here, final AABB box) {
        // Nobody was there when it was asked. Whoever is near enough to come there is in the plan.
    }

    @Override
    public void looksAtPoints(final Here here) {
        // others read copies, and whoever takes a point has the write right
    }

    // ---- to look at

    /** For {@code /weft team}. Main thread, between ticks. */
    public static List<String> describe() {
        if (!ENABLED) {
            return List.of("team: off, start the server with -Dweft.areas=true -Dweft.team=true");
        }
        final List<String> lines = TEAM.report();
        lines.addAll(Kind.describe());
        return lines;
    }

    /** What was counted since the last report. */
    private List<String> report() {
        final List<String> lines = new ArrayList<>();
        long ran = 0L, plan = 0L, run = 0L, idle = 0L, wait = 0L, uses = 0L, edges = 0L, contacts = 0L, swaps = 0L, looks = 0L, wide = 0L, newborns = 0L, waits = 0L, rights = 0L, rightWaits = 0L,
            calls = 0L;
        for (final Member member : this.plan.members) {
            ran += member.ran;
            plan += member.planNanos;
            run += member.runNanos;
            idle += member.idleNanos;
            wait += member.waitNanos;
            uses += member.usesMade;
            edges += member.edgesMade;
            contacts += member.contacts;
            swaps += member.swaps;
            looks += member.looks;
            wide += member.wide;
            newborns += member.newborns;
            member.newborns = 0L;
            waits += member.waits;
            rights += member.rights;
            rightWaits += member.rightWaits;
            calls += member.calls;
            member.ran = member.planNanos = member.runNanos = member.idleNanos = member.waitNanos = member.usesMade = member.edgesMade = member.contacts = member.swaps = member.looks
                = member.wide = member.waits = member.rights = member.rightWaits = member.calls = 0L;
        }
        final double passes = Math.max(1, this.logged);
        final double turns = Math.max(1L, ran);
        lines.add(String.format(Locale.ROOT, "%d passes, %.0f turns each, %.1f us on the clock, threads: plan %.1f, turns %.1f, idle %.1f, waiting in a turn %.1f us", this.logged,
            ran / passes, this.passNanos / passes / 1e3, plan / passes / 1e3, run / passes / 1e3, idle / passes / 1e3, wait / passes / 1e3));
        lines.add(String.format(Locale.ROOT, "per 1000 turns: uses %.1f, orders %.1f, not planned: writes %.3f (in another order %.3f), looks %.3f, searches %.3f, new ones %.3f; waited %.3f, write right %.2f"
            + " (waited %.3f), calls %.2f, fences %.2f", uses * 1e3 / turns, edges * 1e3 / turns, contacts * 1e3 / turns, swaps * 1e3 / turns, looks * 1e3 / turns, wide * 1e3 / turns, newborns * 1e3 / turns,
            waits * 1e3 / turns, rights * 1e3 / turns, rightWaits * 1e3 / turns, calls * 1e3 / turns, this.fencesSeen * 1e3 / turns));
        for (int kind = 0; kind < 2; ++kind) {
            for (int threads = 0; threads <= MOST_COUNTED; ++threads) {
                final long[] sums = this.sumsOf[kind][threads];
                if (sums[0] != 0L) {
                    final double us = sums[0] * 1e3;
                    lines.add(String.format(Locale.ROOT, "%s on %d threads: %d passes, %.0f turns each, %.1f us on the clock, all threads: plan %.1f, turns %.1f, idle %.1f us",
                        kind == 0 ? "entities" : "players", threads, sums[0], sums[1] / (double)sums[0], sums[2] / us, sums[3] / us, sums[4] / us, sums[5] / us));
                    Arrays.fill(sums, 0L);
                }
            }
        }
        Arrays.fill(this.sumsBefore, 0L);
        if (SIMULATE) {
            final StringBuilder line = new StringBuilder("the order allows");
            for (int i = 1; i < SIMULATED.length; ++i) {
                line.append(String.format(Locale.ROOT, " %.2fx on %d", (double)this.simulated[0] / Math.max(1L, this.simulated[i]), SIMULATED[i]));
            }
            lines.add(line.append(" threads").toString());
            Arrays.fill(this.simulated, 0L);
        }
        synchronized (this.holes) {
            this.holes.entrySet().stream().sorted((first, second) -> second.getValue() - first.getValue()).limit(12)
                .forEach(hole -> lines.add("  " + hole.getValue() + " times: " + hole.getKey()));
            this.holes.clear();
        }
        this.logged = 0;
        this.passNanos = 0L;
        this.fencesSeen = 0L;
        this.windowContacts = 0L;
        return lines;
    }

    @SuppressWarnings("unchecked")
    static <T extends Throwable> T unchecked(final Throwable thrown) throws T {
        throw (T)thrown;
    }
}
