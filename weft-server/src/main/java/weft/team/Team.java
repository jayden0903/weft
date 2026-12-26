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
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.entity.EntityTickList;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import weft.Picture;
import weft.Switch;
import weft.Weft;
import weft.area.Area;
import weft.area.Areas;
import weft.area.Cause;
import weft.area.Crew;
import weft.area.Here;
import weft.area.Watcher;
import weft.area.Work;
import weft.lane.Held;
import weft.lane.Lane;
import weft.lane.PluginChannels;
import weft.net.ChunkSends;
import weft.net.Tape;
import weft.net.TapeStrip;
import weft.net.TapeStrips;
import weft.net.TrackerPass;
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
 * <p><b>Calls.</b> While a listener runs, nobody else does: {@link #stop} waits until every member is between two turns or stands at a call itself. Turns of which it is known before that they call are
 * {@link LoudTurns loud}: only the main thread takes them, so nobody has to wait for it in the middle of a turn, and plugins hear them in the order of the list.</p>
 *
 * <p><b>The box rule.</b> With {@code weft.lane.box} the others go on while listeners run in a turn of the main thread, as long as these only touch what the turn may touch itself: by the plan nobody
 * else has it then, and it is held like everything that a turn writes. The first gate that asks for anything else (another entity, a block, a list, something that nobody can follow) stops everybody, until
 * the listeners are done.</p>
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

    public static final Switch SWITCH = Switch.of("team", weft.area.Defaults.PARALLEL, weft.area.OneThread.TOLD);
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
    static final int LOG = Integer.getInteger("weft.team.log", 0);
    /** Measures every turn and works out how fast several threads could be. Only for one thread. */
    private static final boolean SIMULATE = Boolean.getBoolean("weft.team.simulate");
    private static final int[] SIMULATED = {1, 2, 4, 6, 8, 16};
    /** Only to look at the price: with one thread every other eight ticks are run as a team of one. */
    private static final boolean ONE = Boolean.getBoolean("weft.team.one");
    /** {@code file,first,last}: writes the turns of these passes of entities into a file. */
    private static final String[] DUMP = System.getProperty("weft.team.dump", "").split(",");
    private static final int DUMP_FROM = DUMP.length == 3 ? Integer.parseInt(DUMP[1]) : Integer.MAX_VALUE;
    private static final int DUMP_TO = DUMP.length == 3 ? Integer.parseInt(DUMP[2]) : 0;
    private static final boolean TIME_TURNS = SIMULATE || DUMP.length == 3;
    /** Fewer entities are not worth it. */
    static final int LEAST = Integer.getInteger("weft.team.least", 64);
    /** Tests want a team whether it is worth it or not. */
    private static final boolean ALL_THREADS = LEAST <= 1 || ALWAYS || CHECK || Weft.VERIFY || WRITE_KNOWN != null;

    /** What the turns send goes out when all of them are over, in the order of the list. Off: each thread sends at once. */
    private static final Switch SENDS_LATER = Switch.of("team.strips", true);
    private static final int STRIP = 32;
    private static final int BATCH = 8;
    /** So many turns at most are taken over from another thread at once. */
    private static final int HELP = Integer.getInteger("weft.team.help", 4);
    private static final boolean SHARES = !"false".equals(System.getProperty("weft.team.shares"));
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
            HOLDER = MethodHandles.lookup().findVarHandle(Entity.class, "weft$holder", int.class);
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
    private static final int LEADERS = 13 * LINE;  // for each member, or what is left of its share
    private static final VarHandle INTS = Plan.INTS;
    private static final VarHandle LONGS = MethodHandles.arrayElementVarHandle(long[].class);

    /** The parts of the end of a pass, in front of the team that counts them. */
    private static final String[] ENDS = {"threads out", "threads asleep", "list", "caches", "packets", "channels", "books"};
    private static final Team TEAM = new Team();
    private static boolean running;
    private static int passes;

    // ---- the pass. Written by the main thread before it is published
    private final PlayerPlan playerPlan = new PlayerPlan();
    private final CardPlan entityPlan = new CardPlan();
    private Plan plan = this.entityPlan;
    /** Those of the entities, or null while the players have the second half of their turns. */
    @Nullable
    private Cards cards;
    private Member[] members = {};
    /** The threads take the turns as {@link Plan#run} says. */
    private boolean shares;
    private Area area;
    private ServerLevel level;
    private AreaState areaState;
    private Round round;
    private boolean sendsLater;
    private int size;
    /** So many have come since the plan was made. They are behind all others in the list, and have their turns when those are over. */
    private int tail;
    private int count;
    private long seed;
    private int firstId;
    private long firstScheduled;

    private int[] shared = new int[LINE];
    private int[] ring = {};
    /** So many fences are behind us. */
    private volatile int segment;
    /** So long a member spins while the main thread has stopped it, as it does without a turn. A nap costs more than most listeners take. */
    private static final long REST_NANOS = 1_000_000L;
    /** A line for each pass: only to look at. */
    private static final boolean PASSES = Boolean.getBoolean("weft.team.log.passes");
    private final long[] passBefore = new long[9];

    /** Nobody but the main thread runs, and it may write everything. Written by the main thread only. */
    private volatile boolean stopped;
    /** So many members have given up their cores until {@link #go}, or are about to. */
    private final java.util.concurrent.atomic.AtomicInteger asleep = new java.util.concurrent.atomic.AtomicInteger();
    /** The others stand still until the turn of the main thread is over, not only until its listeners are done. Main thread. */
    private boolean untilEnd;
    /** How often listeners are done, written by the main thread before the others go on. Each member has a MainEpoch of its own, and what it has seen may be different now. */
    private volatile int heard;
    /** The next turn of the main thread wants them to stand still as well. Main thread. */
    private boolean stays;
    /**
     * The main thread runs listeners in the turn of this one, its own or that of a member that stands at a call, and the others go on until these ask for something else than what this turn may touch.
     * Written by the main thread, under the lock of {@link #standing}.
     */
    @Nullable
    private Member listening;
    /** When listeners were done the last time. */
    private volatile long listenedAt;
    @Nullable
    private volatile Throwable failure;
    /** Who may write what is not an entity. */
    @SuppressWarnings("unused")
    @Nullable
    private volatile Member right;
    private final Object standing = new Object();

    // ---- what the main thread does before its first turn, see Round.before
    /** Null if the round has nothing like that. */
    @Nullable
    private Runnable before;
    /**
     * The main thread does it right now, beside the turns of the others. It has the write right until it is over, and is asked nothing: whoever could touch the same thing has not begun, and who asks for
     * the right waits. Calls wait too. Written by the main thread.
     */
    private volatile boolean isBefore;
    /** After so many listeners there the others stand still until it is over, and for some time nothing is done beside them. */
    private static final int MOST_HEARD = 4;
    private static final int HEARD_AGAIN = 200;
    private int heardBefore;
    private int restsBefore;
    private final LoudTurns.Share beforeShare = new LoudTurns.Share();
    /** What it has scheduled comes before that of all turns. */
    private static final long TICKS_BEFORE = 1L << 20;
    // since the last report
    private long befores;
    private long beforeNanos;
    private long heldTurns;
    private long heardInAll;
    /** Passes of entities whose packets went out only then, and how long all of that took. */
    private long kept;
    private long keptNanos;
    /** Verify mode: what the main thread has touched, and what turns have that began before it was done. */
    private final java.util.Set<Entity> touchedBefore = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.Set<Entity> touchedBeside = java.util.concurrent.ConcurrentHashMap.newKeySet();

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
    /** Every 8 ticks another number of threads, to compare them in the same server at the same time. A letter behind the number: w without {@link Warming}, p without {@link Ahead}, b with batches of the same size to the end. */
    private static final String[] ROTATE = System.getProperty("weft.team.rotate", "").isEmpty() ? null : System.getProperty("weft.team.rotate").split(",");
    private static final boolean WARM = !"false".equals(System.getProperty("weft.team.warm"));
    private static final boolean GUIDED = !"false".equals(System.getProperty("weft.team.guided"));
    private static final boolean AHEAD = !"false".equals(System.getProperty("weft.team.ahead"));
    private final Warming warming = new Warming();

    private static int variant() {
        return (net.minecraft.server.MinecraftServer.currentTick >> 3) % ROTATE.length;
    }

    static int rotated() {
        return ROTATE == null ? 0 : Math.min(Crew.parallelism(), Integer.parseInt(ROTATE[variant()].replaceAll("[a-z]", "")));
    }

    private static boolean isTried(final char letter) {
        return ROTATE != null && ROTATE[variant()].indexOf(letter) >= 0;
    }

    /** Where the passes with so many threads are counted. */
    private static int counted(final int threads) {
        return ROTATE == null ? Math.min(threads, MOST_COUNTED) : variant();
    }

    /** The clock of each pass, for the median. */
    private final it.unimi.dsi.fastutil.ints.IntArrayList[][] clocksOf = new it.unimi.dsi.fastutil.ints.IntArrayList[2][MOST_COUNTED + 1];

    private void countClock(final int kind, final int at, final long nanos) {
        if (LOG == 0) {
            return; // nobody asks for them
        }
        if (this.clocksOf[kind][at] == null) {
            this.clocksOf[kind][at] = new it.unimi.dsi.fastutil.ints.IntArrayList();
        }
        this.clocksOf[kind][at].add((int)nanos);
    }

    private String medians(final int kind, final int at) {
        final int[] clocks = this.clocksOf[kind][at] == null ? new int[] {0} : this.clocksOf[kind][at].toIntArray();
        this.clocksOf[kind][at] = null;
        Arrays.sort(clocks);
        return String.format(Locale.ROOT, ", clock median %.1f quartile %.1f us", clocks[clocks.length / 2] / 1e3, clocks[clocks.length / 4] / 1e3);
    }
    /** For each kind of round and number of threads: passes, turns, time on the clock and over all threads the plan, the turns, idle. */
    private final long[][][] sumsOf = new long[2][MOST_COUNTED + 1][SUMS];
    private final long[] sumsBefore = new long[SUMS];
    private int[] turnNanos = {};
    private long[] turnStart = {};
    private byte[] turnMember = {};
    private final long[][][] countsOf = new long[2][MOST_COUNTED + 1][CoreCounts.PHASES * CoreCounts.NUMBERS];
    private static final CoreCounts PLAIN = new CoreCounts();
    private final long[] simulated = new long[SIMULATED.length];
    private long passNanos;
    private long fencesSeen;
    private final int[] windowPasses = new int[2]; // of the entities and of the players
    private final long[] windowTurns = new long[2];
    private final long[] windowContacts = new long[2];
    /** Of the entities and of the players. */
    private final LoudTurns.Share[] loudShare = {new LoudTurns.Share(), new LoudTurns.Share()};
    // since the last report
    private long loudTurns;
    private long loudNanos;
    private long aloneTurns;
    private long aloneNanos;
    private long loudWaits;
    private long loudWaitNanos;
    private long loudListeners;
    private long wideListeners;
    private int listened;
    private long stops;
    private long stopNanos;
    private long stoppedNanos;
    private long stoppedAt;
    private long contactsBefore;

    private Team() {
    }

    /** Whether several threads run the turns of these right now. */
    static boolean isRunning(final Cards cards) {
        return running && TEAM.cards == cards;
    }

    static int passes() {
        return passes;
    }

    // ---- for the server

    /** Whether several threads run the turns of a level right now. */
    public static boolean isRunning() {
        return ENABLED && running;
    }

    /** Whether the {@link Crew} is there for the parts of a tick. */
    public static boolean isUsed() {
        return ENABLED && SWITCH.on() && !ALONE && !running;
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
        final Here here = Here.now();
        if (isBeforeTurns(here)) { // before all of them
            return ((long)passes * 2L + 1L << 32) - 1L;
        }
        return (long)passes * 2L + 1L << 32 | placeOfTurn(here.turn.entity);
    }

    /** Whether the caller is the main thread, which does something before its first turn while the others have begun. */
    private static boolean isBeforeTurns(final Here here) {
        return TEAM.isBefore && !here.ofAreaThread;
    }

    /** The same for the ids of entities: then it has those that it would have without a team. */
    public static boolean isBeforeTurns() {
        return running && TEAM.isBefore && Here.onServerThread();
    }

    /** What the caller does next can be seen from farther than usual. If it is the main thread before its first turn, the others stand still for it. */
    public static void reachesFar() {
        if (isBeforeTurns()) {
            TEAM.stopBefore();
        }
    }

    /**
     * A player is about to stand somewhere else in the middle of his own turn, and stays there: he has eaten a chorus fruit, for instance. What the main thread does before all of them must not find him
     * there already, so he waits until that is over.
     */
    public static void beforeLeaving() {
        if (!TEAM.isBefore) {
            return;
        }
        final Here here = Here.orNull();
        final Member member = here == null || !here.ofAreaThread ? null : here.turn.member;
        if (member != null && member.here == here && member.running >= 0) {
            TEAM.takeRight(member);
        }
    }

    /** Main thread: whether it does not answer calls now, because what these do comes later in the order of the server. */
    public static boolean holdsCalls() {
        return TEAM.isBefore;
    }

    /** Whether a round may have something for the main thread that it does while the others begin. Main thread. */
    static boolean canHaveWorkBefore() {
        return isWorthwhile() && !ALONE && !LoudTurns.SWITCH.on() && passes >= TEAM.restsBefore;
    }

    private static int placeOfTurn(@Nullable final Entity turn) {
        return turn == null ? Integer.MAX_VALUE : TEAM.cards != null ? turn.weft$cardPlace : turn.weft$turnPlace;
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
        return IDS && running && !isBeforeTurns() ? weft.turn.Turn.currentRandom() : null;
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
        final Here here = Here.now();
        final int place = isBeforeTurns(here) ? -1 : placeOfTurn(here.turn.entity);
        synchronized (TEAM.pathChanges) {
            TEAM.pathChanges.add(new PathChange(place, pos.immutable()));
        }
    }

    // ---- the main thread

    /**
     * The turns of an area, by several threads if that is allowed and worth it. Main thread, which runs the area.
     *
     * @return false if nobody ran, and the caller has to
     */
    public static boolean run(final Here here, final Area area) {
        if (isWorthwhile() && mayRun(area)) {
            final IteratorSafeOrderedReferenceSet<Entity> list = area.entities().weft$entities();
            final int threads = threadsFor(area);
            if (list.weft$end() >= LEAST && threads > 1 || ALONE || ONE) {
                if (run(here, area, new Round.Entities(area, list), threads)) {
                    return true;
                }
            } else {
                ++passes;
            }
        }
        TEAM.ahead.drop();
        if (area.entities().weft$cards != null) {
            area.entities().weft$cards.forget();
        }
        if (woken) { // somebody has left since, and now they are too few
            woken = false;
            TEAM.warming.end();
            Crew.release();
        }
        return false;
    }

    /** Whether several threads may run the turns of its entities in this tick. */
    private static boolean mayRun(final Area area) {
        return Route.decides(area) ? area.route.shares(Route.TURNS) : area.teamRestsUntil - passes <= 0;
    }

    /** Whether there is enough in the area for a team, if it is dear enough. */
    public static boolean isFor(final Area area) {
        return isWorthwhile() && mayRun(area) && (ALONE || area.entities().weft$entities().weft$end() >= LEAST || area.players().size() >= PlayerTurns.LEAST);
    }

    /**
     * The same, but also where its turns have to run on one thread: the others still do what is around the turns, the tracker and the chunks for players.
     */
    public static boolean isLarge(final Area area) {
        return isWorthwhile() && (ALONE || area.entities().weft$entities().weft$end() >= LEAST || area.players().size() >= PlayerTurns.LEAST);
    }

    /**
     * Before the chunks have their tick: from here on hardly anybody moves until the turns begin. So one thread makes the plan, and when the others are done with the tracker they read the entities
     * that they are going to have.
     */
    public static void planAhead(final Area area) {
        if (AHEAD && isWorthwhile() && !ALONE && !isTried('p') && !area.level.players().isEmpty() && area.entities().weft$entities().weft$end() >= LEAST && mayRun(area)) {
            final int threads = threadsFor(area);
            if (threads > 1) {
                TEAM.learnKnown();
                TEAM.ahead.begin(Cards.of(area.entities()), threads, TEAM.loudShare[0].part(threads));
                wake(area, threads);
            }
        }
    }

    /** Main thread: whether the next thing that anybody sends in this area is sent by turns of entities, and {@link #pass} brings the others what was sent before. */
    public static boolean sendsKept(final Area area) {
        return SENDS_LATER.on() && area.crowded && area.ownsLists() && area.level.weft$areas.isAwake() && area.blockEvents().isEmpty() && isWorthwhile() && !ALONE && mayRun(area)
            && area.entities().weft$entities().weft$end() != 0;
    }

    /** Before an entity with a card is written outside of a pass. */
    static void beforeWrite() {
        if (!running) {
            TEAM.ahead.beforeWrite();
        }
    }

    /** Threads are held for a pass that is about to begin. */
    private static boolean woken;

    /** The entities have their turns soon: wakes the threads, which takes longer than a thread needs for its first turns. */
    public static void soon(final Area area) {
        if (isWorthwhile() && !ALONE && area.entities().weft$entities().weft$end() >= LEAST && mayRun(area) && !(woken && Crew.isHolding())) {
            final int threads = threadsFor(area);
            if (threads > 1) {
                wake(area, threads);
            }
        }
    }

    private static void wake(final Area area, final int threads) {
        woken = true;
        if (WARM && !isTried('w') && area.entities().weft$cards != null) {
            TEAM.warming.begin(area.entities().weft$cards, threads);
            Crew.hold(threads - 1, TEAM.warming);
        } else {
            Crew.hold(threads - 1);
        }
    }

    /** One if the turns of this level are over sooner without a team. */
    private static int threadsFor(final Area area) {
        return ROTATE != null ? rotated() : ALL_THREADS || Route.decides(area) ? Crew.teamSize() : area.entities().weft$worth.threads(Crew.teamSize(), area.crowded && !area.comparesEach());
    }

    static boolean run(final Here here, final Area area, final Round round, final int threads) {
        if (!Route.decides(area) && (round.isOfPlayers() ? area.playersRestUntil : area.teamRestsUntil) - passes > 0) {
            ++passes;
            return false;
        }
        if (round.size() == 0) {
            return true;
        }
        TEAM.pass(here, area, round, ALONE ? 1 : threads);
        return true;
    }

    public static boolean isWorthwhile() {
        return ENABLED && SWITCH.on() && (ALONE || Crew.parallelism() != 1 || ONE && (net.minecraft.server.MinecraftServer.currentTick & 8) == 0) && !running;
    }

    /**
     * Whether the team has turns for one more thread at this moment: whoever wants to give the threads something else asks before, so that the turns do not wait for it. Main thread.
     *
     * <p>Prepared: always false, because the team takes all threads that it can use for the whole pass.</p>
     */
    public static boolean wantsHelpers() {
        return false;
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
            TEAM.rest(here);
            task.run();
        }
    }

    static void learnKinds() {
        TEAM.learnKnown();
    }

    /** Before the first plan, also one that is made ahead: a kind that comes first never gets what is known about it, and a thread that plans meanwhile meets interests without a list. Main thread. */
    private void learnKnown() {
        if (!this.begun) {
            this.begun = true;
            Kind.learnKnown();
        }
    }

    private void pass(final Here here, final Area area, final Round round, final int threads) {
        final IteratorSafeOrderedReferenceSet<Entity> list = area.entities().weft$entities();
        final int listEnd = list.weft$end();
        final long start = System.nanoTime();
        final long prepares = Picture.start();
        this.step(-1);
        this.learnKnown();
        if (Weft.VERIFY && Route.decides(area)) {
            weft.Verify.check("kinds.route.pass", area.crowded && area.route.shares(round.isOfPlayers() ? Route.PLAYERS : Route.TURNS), () -> "a team has turns that it should not get in " + area);
        }
        this.area = area;
        this.level = area.level;
        this.round = round;
        this.count = threads;
        this.size = round.size();
        this.prepare();
        if (Record.ON && weft.area.Here.onServerThread()) {
            Record.beginPass();
        }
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
        this.sendsLater = SENDS_LATER.on() && TapeStrips.open(area.level, this.count, this.size + this.tail + (this.before == null ? 0 : 1));
        if (this.before != null) {
            this.beginBefore();
        }
        running = true;
        try {
            Picture.end(Picture.Piece.PREPARE, round.isOfPlayers() ? 1 : 0, prepares);
            if (this.before == null && !this.sendsLater) {
                TapeStrips.sendKept();
            }
            if (this.before != null && !this.sendsLater) {
                this.runBefore(here); // what everybody sends goes out at once, so nobody may be faster
            }
            if (this.count > 1) {
                Crew.publish(work, this.count - 1);
            }
            this.step(0);
            if (this.before == null) {
                TapeStrips.sendKept(); // of the tracker
            }
            if (this.before != null && this.sendsLater) {
                this.runBefore(here);
            }
            ((Pass)work).take();
        } finally {
            this.step(5);
            ((Pass)work).closed = true;
            final long last = Picture.start();
            while (((Pass)work).inside.get() != 0) {
                Lane.between(here); // after a failure somebody can still wait for a call
                Thread.onSpinWait();
            }
            final long finishes = Picture.next(Picture.Piece.LAST, 3, last);
            this.step(6);
            this.endsAt = System.nanoTime();
            if (this.count > 1) {
                Crew.withdraw();
                if (!area.ownsLists() || !weft.area.AreaRun.isShared()) { // else they stay awake until the last area is done
                    Crew.release();
                }
            }
            this.ends(0);
            this.warming.end();
            woken = false;
            this.go();
            if (this.isBefore) { // nobody could begin
                this.isBefore = false;
                this.giveRight(this.members[0]);
            }
            running = false;
            Turns.useOwnRandom(ownRandom);
            Areas.askInPass(false);
            final long x15c = weft.Timings.start();
            area.team = null;
            area.watch = watch;
            this.ends(1);
            if (this.cards != null) {
                this.cards.endPass(); // before the list closes its gaps
            }
            // new ones are behind the last place, in the order in which they came. The order of the list is that of the turns that made them
            list.weft$sortFrom(listEnd, (first, second) -> Long.compare(first.weft$order, second.weft$order));
            area.numberFrom(listEnd);
            list.finishRawIterator();
            weft.Timings.end(weft.Timings.Phase.X_F_LISTS, x15c);
            this.ends(2);
            own.area = before;
            if (alone) {
                Shared.end();
            }
            final long x15t = weft.Timings.start(); this.tellCaches(); weft.Timings.end(weft.Timings.Phase.X_F_CACHES, x15t);
            this.ends(3);
            final long x15s = weft.Timings.start();
            if (this.sendsLater) {
                if (!round.isOfPlayers() && this.failure == null && area.crowded && PlayerTurns.canSendBesideHalves(area) && TapeStrips.keep()) {
                    ++this.kept;
                } else {
                    TapeStrips.close(); // code of plugins that looks at packets runs in here, so the team is over and its lists are in order
                }
                TapeStrips.countInto(this.endPackets[round.isOfPlayers() ? 1 : 0]);
            }
            weft.Timings.end(weft.Timings.Phase.X_F_STRIPS, x15s);
            this.ends(4);
            PluginChannels.sendAll();
            this.ends(5);
            final long x15e = weft.Timings.start(); this.end(System.nanoTime() - start); weft.Timings.end(weft.Timings.Phase.X_F_END, x15e);
            this.ends(6);
            this.step(7);
            Picture.end(Picture.Piece.FINISH, round.isOfPlayers() ? 1 : 0, finishes);
        }
        final Throwable failure = this.failure;
        if (failure != null) {
            this.failure = null;
            this.plan.forget();
            if (this.cards != null) {
                this.cards.forget();
            }
            this.ring = new int[0];
        }
        // the level can be gone before the next pass
        this.area = null;
        this.level = null;
        this.areaState = null;
        this.round = null;
        this.cards = null;
        this.before = null;
        if (failure != null) {
            throw Team.<RuntimeException>unchecked(failure);
        }
    }

    private void prepare() {
        if (this.members.length < this.count) {
            final Member[] more = Arrays.copyOf(this.members, this.count);
            for (int i = this.members.length; i < this.count; ++i) {
                more[i] = new Member(i);
            }
            this.members = more;
        }
        this.tail = 0;
        this.before = this.round.before();
        if (this.round.isOfPlayers()) {
            this.plan = this.playerPlan;
            this.cards = null;
            this.planned = false;
            this.playerPlan.prepare(this.round, this.size, this.count, (this.before == null ? this.loudShare[1] : this.beforeShare).part(this.count));
        } else {
            final long start = System.nanoTime();
            this.plan = this.entityPlan;
            this.cards = Cards.of(this.area.entities());
            this.planned = this.ahead.take(this.cards, this.count);
            if (this.planned) {
                this.tail = this.size - this.plan.size;
                this.size = this.plan.size;
            } else {
                this.entityPlan.prepare(this.cards, this.size, this.count, this.loudShare[0].part(this.count));
            }
            if (CHECK || Weft.VERIFY) {
                this.checkCards();
                if (this.tail > 0) {
                    this.checkTail();
                }
            }
            this.cardNanos += System.nanoTime() - start;
        }
        final int numbers = LEADERS + this.count * LINE;
        if (this.shared.length < numbers) {
            this.shared = new int[numbers];
        } else {
            for (int i = LINE; i < numbers; i += LINE) {
                this.shared[i] = 0;
            }
        }
        if (this.ring.length < this.size) {
            this.ring = new int[this.plan.waits.length];
            Arrays.fill(this.ring, -1);
        }
        if (this.planned) {
            this.divide();
        }
        if (PASSES) {
            System.arraycopy(new long[] {this.loudTurns, this.loudListeners, this.wideListeners, this.stops, this.stopNanos, this.stoppedNanos, this.aloneNanos, this.served, this.servedBeside}, 0, this.passBefore, 0, 9);
        }
        this.segment = 0;
        this.stopped = this.untilEnd = this.stays = false;
        this.listening = null;
        this.loudNow = this.servedNow = 0L;
        this.changed = 0;
        for (final Member member : this.members) {
            member.reset();
            member.seenChanges = 0;
        }
        if (IDS) {
            this.firstId = Entity.weft$ids(0);
        }
        this.firstScheduled = this.area.subTicks(0L) + (this.before == null ? 0L : TICKS_BEFORE);
        if (TIME_TURNS) {
            this.turnNanos = new int[this.size + this.tail];
            this.turnStart = new long[this.size + this.tail];
            this.turnMember = new byte[this.size + this.tail];
        }
    }

    private long cardNanos;
    /** What the main thread does in a pass of entities, one after the other: up to the publication, first step, second step, waits for the others there, third step, turns with idle time, waits
     * for the others, everything after. Per number of threads. */
    private static final int STEPS = 8;
    private static final String[] STEP_NAMES = {"start", "enter", "use", "wait", "link", "turns", "wait", "end"};
    private final long[][] stepsOf = new long[MOST_COUNTED + 1][STEPS];
    private long stepAt;

    /** Main thread. This step is over. */
    /** To look at: how long the parts of the end of a pass take, for entities and for players. */
    private final long[][] endNanos = new long[2][ENDS.length];
    private final int[] endCount = new int[2];
    private final long[][] endPackets = new long[2][3];
    private long endsAt;

    private void ends(final int part) {
        if (weft.Weft.TIMINGS) {
            final long now = System.nanoTime();
            final int kind = this.round != null && this.round.isOfPlayers() ? 1 : 0;
            this.endNanos[kind][part] += now - this.endsAt;
            this.endsAt = now;
            if (part == ENDS.length - 1 && ++this.endCount[kind] == 400) {
                final StringBuilder line = new StringBuilder(kind == 0 ? "[weft-ends] entities, us:" : "[weft-ends] players, us:");
                for (int i = 0; i < ENDS.length; ++i) {
                    line.append(' ').append(ENDS[i]).append(' ').append(Math.round(this.endNanos[kind][i] / 40_000.0) / 10.0);
                    this.endNanos[kind][i] = 0L;
                }
                this.endCount[kind] = 0;
                LOGGER.info("{}; {}", line, TapeStrips.describe(this.endPackets[kind], 400.0));
                if (TapeStrips.NAMES != null) {
                    final StringBuilder names = new StringBuilder("[weft-ends] to one player each, since the last line:");
                    TapeStrips.NAMES.forEach((name, count) -> names.append(' ').append(name).append(' ').append(count[0]));
                    TapeStrips.NAMES.clear();
                    LOGGER.info(names.toString());
                }
                java.util.Arrays.fill(this.endPackets[kind], 0L);
            }
        }
    }

    private void step(final int step) {
        if (LOG != 0) {
            final long now = System.nanoTime();
            if (step >= 0 && this.cards != null) {
                this.stepsOf[counted(this.count)][step] += now - this.stepAt;
            }
            this.stepAt = now;
        }
    }

    /** The time of all turns of the members so far. */
    private long workBefore;

    private void checkCards() {
        for (int i = 0; i < this.size; ++i) {
            final Entity entity = this.round.at(i);
            if (entity != this.cards.entities[i]) {
                throw new IllegalStateException("The cards have " + this.cards.entities[i] + " at " + i + ", the list has " + entity);
            }
            final String wrong = entity == null ? null : this.cards.compare(i);
            if (Weft.VERIFY) {
                weft.Verify.check("teamcards", wrong == null, () -> wrong + " of " + entity);
            }
            if (wrong != null) {
                synchronized (this.holes) {
                    this.holes.merge("the card of " + this.cards.kinds[i].name() + " has the wrong " + wrong, 1, Integer::sum);
                }
                this.cards.write(entity, i);
            }
        }
    }

    private int dumped;

    private void dump(final long nanos) {
        if (this.dumped++ > DUMP_TO - DUMP_FROM) {
            return;
        }
        final StringBuilder out = new StringBuilder(this.size * 100);
        final long start = System.nanoTime() - nanos;
        out.append("P ").append(net.minecraft.server.MinecraftServer.currentTick).append(' ').append(this.size).append(' ').append(this.count).append(' ').append(nanos).append('\n');
        for (int i = 0; i < this.size; ++i) {
            final Entity entity = this.plan.entities[i];
            if (entity == null) {
                out.append("0\n");
                continue;
            }
            final AABB box = entity.getBoundingBox();
            final Vec3 way = entity.getDeltaMovement();
            out.append(entity.getId()).append(' ').append(this.plan.kinds[i].name()).append(' ').append(this.plan.stateOf(i)).append(' ').append(this.plan.resource[i]).append(' ')
                .append(this.plan.waitsBefore == null ? 0 : this.plan.waitsBefore[i]).append(' ').append(this.turnNanos[i]).append(' ').append(this.turnMember[i]).append(' ').append(this.turnStart[i] - start).append(' ');
            for (final double number : new double[] {box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, way.x, way.y, way.z}) {
                out.append(Math.round(number * 1000.0) / 1000.0).append(' ');
            }
            out.append(entity.activatedTick - net.minecraft.server.MinecraftServer.currentTick).append(' ');
            this.plan.describeUses(i, out);
            out.append('\n');
        }
        try {
            java.nio.file.Files.writeString(java.nio.file.Path.of(DUMP[0]), out, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (final java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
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

    private void logPass(final long nanos, final long work) {
        final long[] now = {this.loudTurns, this.loudListeners, this.wideListeners, this.stops, this.stopNanos, this.stoppedNanos, this.aloneNanos, this.served, this.servedBeside};
        final StringBuilder line = new StringBuilder("[weft-pass]");
        for (int i = 0; i < 7; ++i) {
            line.append(' ').append(now[i] - this.passBefore[i]);
        }
        LOGGER.info("{} {} {} {} {} {} {} {} {} {}", line, this.round.isOfPlayers() ? 1 : 0, this.plan.loud.on, this.plan.loud.box, this.size, nanos, this.loudNow, work, now[7] - this.passBefore[7],
            now[8] - this.passBefore[8]);
    }

    private void end(final long nanos) {
        if (Record.ON && Record.now) {
            final long over = System.nanoTime();
            Record.endPass(this.plan, this.members, this.count, this.round.isOfPlayers(), over - nanos, over);
        }
        this.passNanos += nanos;
        this.fencesSeen += this.plan.fenceCount;
        if (IDS) {
            Entity.weft$ids((this.size + this.tail) * IDS_OF_A_TURN);
        }
        this.area.subTicks((this.before == null ? 0L : this.firstScheduled - this.area.subTicks(0L)) + (long)(this.size + this.tail) * TICKS_OF_A_TURN);
        if (SIMULATE && this.failure == null) {
            for (int i = 0; i < SIMULATED.length; ++i) {
                this.simulated[i] += this.plan.simulate(SIMULATED[i], this.turnNanos);
            }
        }
        if (DUMP_FROM <= passes && !this.round.isOfPlayers()) {
            this.dump(nanos);
        }
        this.round.over(this.plan, this.count, nanos);
        this.plan.release();
        final int kind = this.round.isOfPlayers() ? 1 : 0;
        long contacts = 0L;
        long work = 0L;
        for (final Member member : this.members) {
            for (final Member.Learned learned : member.learned) {
                if (learned.type() == null) {
                    learned.kind().learnLinks(learned.state());
                } else {
                    learned.kind().learn(learned.state(), learned.type(), learned.range(), learned.high());
                }
            }
            member.learned.clear();
            contacts += member.contacts;
            work += member.runNanos;
        }
        if (!this.round.isOfPlayers()) {
            final Worth worth = this.area.entities().weft$worth;
            worth.took(work - this.workBefore);
            if (!this.area.crowded || this.area.comparesEach()) {
                worth.compare(nanos, true, Crew.teamSize());
            }
        }
        if (PASSES) {
            this.logPass(nanos, work - this.workBefore);
        }
        this.loudNanos += this.loudNow;
        final long own = this.loudNow + this.servedNow; // who stands at a call counts it as his work too
        if (this.before == null) {
            this.loudShare[kind].took(own, Math.max(0L, work - this.workBefore - own));
        } else {
            this.beforeShare.took(this.beforeNow, Math.max(0L, work - this.workBefore));
        }
        if (kind == 0 && ++this.listened % WINDOW == 0) { // not after the players: a helper may be making the plan of the entities then
            Kind.listen();
        }
        this.workBefore = work;
        ++this.logged;
        if (LOG != 0 || weft.Weft.TIMINGS) {
            this.countPass(nanos);
        }
        if (Route.decides(this.area)) {
            if (kind == 0) {
                this.area.route.hadStops(this.plan.stops(), this.size);
            }
        } else if (!ALONE && !IDS && this.failure == null) {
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

    /** This area gets no team in this tick. Any thread that runs areas. */
    public static void alone(final Area area, final java.util.function.Consumer<Entity> turn) {
        if (area.entities().weft$cards != null) {
            area.entities().weft$cards.forget(); // nobody writes them now
        }
        final long start = System.nanoTime();
        weft.turn.Turns.forEach(area.level, area.entities(), turn);
        area.entities().weft$worth.took(System.nanoTime() - start);
    }

    /** The main thread runs the list without a team, or has done so: only counted. */
    public static void plain(final Area area, final long start) {
        if (!ENABLED) {
            return;
        }
        if (start == 0L) {
            PLAIN.start();
            return;
        }
        final long took = System.nanoTime() - start;
        area.entities().weft$worth.took(took);
        if (!area.crowded || area.comparesEach()) {
            area.entities().weft$worth.compare(took, false, Crew.teamSize());
        }
        if (LOG == 0 || area.entities().weft$entities().weft$end() < LEAST) {
            return;
        }
        final long[] into = TEAM.sumsOf[0][counted(0)];
        final long nanos = System.nanoTime() - start;
        ++into[0];
        into[1] += area.entities().weft$entities().weft$end();
        into[2] += nanos;
        into[4] += nanos;
        PLAIN.end(CoreCounts.TURNS);
        TEAM.countCores(0, counted(0), PLAIN);
        TEAM.countClock(0, counted(0), nanos);
    }

    private void countCores(final int kind, final int threads, final CoreCounts counts) {
        final long[] into = this.countsOf[kind][threads];
        for (int i = 0; i < into.length; ++i) {
            into[i] += counts.sums[i];
            counts.sums[i] = 0L;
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
        for (final Member member : this.members) {
            sums[3] += member.planNanos;
            sums[4] += member.runNanos;
            sums[5] += member.idleNanos;
        }
        final long[] into = this.sumsOf[this.round.isOfPlayers() ? 1 : 0][counted(this.count)];
        this.countClock(this.round.isOfPlayers() ? 1 : 0, counted(this.count), nanos);
        for (int i = 0; i < SUMS; ++i) {
            into[i] += i < 3 ? sums[i] : sums[i] - this.sumsBefore[i];
        }
        if (CoreCounts.ON) {
            for (final Member member : this.members) {
                this.countCores(this.round.isOfPlayers() ? 1 : 0, counted(this.count), member.counts);
            }
        }
        clockNanos += nanos;
        workNanos += sums[3] - this.sumsBefore[3] + sums[4] - this.sumsBefore[4];
        System.arraycopy(sums, 0, this.sumsBefore, 0, SUMS);
    }

    /** One thread runs a place whose plans are not good, or where hardly anything can run at the same time. */
    private void judge(final long contacts) {
        final int kind = this.round.isOfPlayers() ? 1 : 0;
        String why = null;
        if (this.plan.fenceCount > 2 && !LoudTurns.SWITCH.tested()) { // else the side without loud turns would put the other one to rest as well
            final int stops = this.plan.stops();
            if (stops > 2 && stops * TURNS_FOR_A_FENCE > this.size) {
                why = this.plan.fenceCount + " of " + this.size + " turns have to run alone, in " + stops + " places";
            }
        }
        this.windowTurns[kind] += this.size;
        this.windowContacts[kind] += contacts - this.contactsBefore;
        this.contactsBefore = contacts;
        if (++this.windowPasses[kind] == WINDOW) {
            final long more = this.windowContacts[kind];
            if (more * TURNS_FOR_A_CONTACT > this.windowTurns[kind] && passes > WINDOW * 2) {
                why = more + " contacts in " + this.windowTurns[kind] + " turns were not planned";
            }
            this.windowContacts[kind] = 0L;
            this.windowTurns[kind] = 0L;
            this.windowPasses[kind] = 0;
        }
        if (why != null) {
            if (kind == 1) {
                this.area.playersRestUntil = passes + PENALTY;
            } else {
                this.area.teamRestsUntil = passes + PENALTY;
            }
            LOGGER.info("[weft-team] {} runs the turns of its {} on one thread for the next 10 minutes: {}", this.area, kind == 1 ? "players" : "entities", why);
        }
    }

    // ---- what comes before the first turn of the main thread

    private long beforeNow;

    private void beginBefore() {
        final Member own = this.members[0];
        own.hasRight = true;
        this.right = own;
        own.state = Member.RUN;
        this.heardBefore = 0;
        this.isBefore = true;
        if (Weft.VERIFY || CHECK) {
            this.touchedBefore.clear();
            this.touchedBeside.clear();
        }
    }

    /** Main thread, which has the area. It belongs to nobody's turn, so what it does is what it would do without a team. */
    private void runBefore(final Here here) {
        final Member own = this.members[0];
        final long start = System.nanoTime();
        final TapeStrip strip = this.sendsLater ? TapeStrips.of(0) : null;
        try {
            TapeStrips.sendKept(); // the turns of the entities come before everything else
            this.keptNanos += System.nanoTime() - start;
            here.turn.strip = strip;
            if (strip != null) {
                TapeStrips.begin(strip, 0);
            }
            this.before.run();
        } catch (final Throwable thrown) {
            synchronized (this.standing) {
                if (this.failure == null) {
                    this.failure = thrown;
                }
            }
        } finally {
            if (strip != null) {
                TapeStrips.end(strip, 0);
            }
            here.turn.strip = null;
            this.stays = false;
            this.go();
            this.isBefore = false;
            this.giveRight(own);
            own.state = Member.REST;
        }
        ++this.befores;
        this.heardInAll += this.heardBefore;
        this.beforeNanos += this.beforeNow = System.nanoTime() - start;
        if (this.heardBefore > MOST_HEARD) {
            this.restsBefore = passes + HEARD_AGAIN;
        }
    }

    /** Main thread, in the middle of it: listeners run, or something that may touch everything. Nobody else runs until the next step of it. */
    private void stopBefore() {
        if (++this.heardBefore > MOST_HEARD) {
            this.stays = true;
        }
        this.stop();
    }

    /** Main thread, when there is a plan: those who have waited for {@link #before} go on, and wait only for other turns now. */
    private void freeHeld() {
        final Member.Ints held = this.plan.held();
        this.heldTurns += held.size;
        final int to = this.plan.fenceCount == 0 ? this.size : this.plan.fences[0]; // whoever comes behind that is looked at again there
        for (int i = 0; i < held.size; ++i) {
            final int turn = held.values[i];
            if ((int)INTS.getAndAdd(this.plan.waits, turn, -1) == 1 && turn < to && (this.shares || this.isFree(turn))) {
                INTS.setRelease(this.ring, (int)INTS.getAndAdd(this.shared, RING_TAIL, 1), turn);
            }
        }
    }

    /** Verify mode, main thread, in the middle of it: whether a turn that has begun could touch the same. */
    private void checkBefore(final Entity entity) {
        if (this.stopped || !(Weft.VERIFY || CHECK)) {
            return;
        }
        this.touchedBefore.add(entity);
        final boolean begun = entity instanceof final net.minecraft.server.level.ServerPlayer player && player.weft$secondHalf == net.minecraft.server.MinecraftServer.currentTick
            || (int)HOLDER.getAcquire(entity) != 0 || this.touchedBeside.contains(entity);
        weft.Verify.check("crowd.blocks", !begun, () -> "a block entity touches " + entity + ", whose turn or that of somebody who writes it has begun");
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
                this.team.takePart(this.team.members[slot]);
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
        here.turn.strip = this.sendsLater ? TapeStrips.of(member.slot) : null;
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
            here.turn.strip = null;
            here.turn.tape = tape;
            if (here.ofAreaThread) {
                here.area = null;
                state.area = null;
            }
        }
    }

    /** For tests: whether the plan knows everybody who reaches those that came after it. */
    private void checkTail() {
        final int missed = CardPlan.missedBy(this.entityPlan, this.size + this.tail);
        this.tailsChecked += this.tail;
        if (missed != 0) {
            LOGGER.error("[weft-team] tick {}: {} turns reach somebody new, and the plan does not know it", net.minecraft.server.MinecraftServer.currentTick, missed);
        }
        if (this.tailsChecked >= this.tailsTold * 2L) {
            this.tailsTold = Math.max(1L, this.tailsChecked);
            LOGGER.info("[weft-team] checked {} new ones behind the plan", this.tailsChecked);
        }
    }

    private long tailsChecked;
    private long tailsTold;

    /** There is a plan from before the pass. */
    private boolean planned;
    private final Ahead ahead = new Ahead(this.entityPlan);

    private void divide() {
        this.shares = ORDER.isEmpty() && !ALONE && this.plan.fenceCount == 0 && SHARES;
        if (this.shares) {
            final Member.Ints first = this.plan.first(this.count);
            for (int i = 0; i < first.size; ++i) {
                this.ring[i] = first.values[i];
            }
            this.shared[RING_TAIL] = first.size;
            this.share();
        }
    }

    private void runAll(final Member member) throws Throwable {
        final long start = System.nanoTime();
        member.counts.start();
        final Plan plan = this.plan;
        if (this.planned) {
            this.runTurns(member, start);
            return;
        }
        // the main thread comes later if it has something else to do before, so whoever is here first does what one thread has to do
        final boolean leads = this.before == null ? member.slot == 0 : this.take(0, 1) == 0;
        if (this.before != null && member.slot != 0) {
            this.goOn(member); // listeners do not run beside a plan either
        }
        final int looks = plan.looks();
        if (looks != 0) {
            for (int piece; (piece = this.take(3, looks)) >= 0; ) {
                plan.look(piece);
                this.done(3);
            }
            if (leads && !this.await(3, looks, 0)) {
                return;
            }
        }
        if (leads) {
            final long enters = Picture.start();
            plan.enter(member);
            Picture.end(Picture.Piece.ENTER, 0, enters);
            this.done(0);
            this.step(1);
        } else if (!this.await(0, 1, member.slot)) {
            return;
        }
        for (int piece; (piece = this.take(1, plan.pieceCount)) >= 0; ) {
            final long uses = Picture.start();
            plan.use(piece);
            Picture.end(Picture.Piece.USE, piece, uses);
            this.done(1);
        }
        if (leads) {
            this.step(2);
            if (!this.await(1, plan.pieceCount, 0)) return;
            this.step(3);
            final long links = Picture.start();
            plan.link(member, this.count);
            this.divide();
            Picture.end(Picture.Piece.LINK, 0, links);
            this.done(2);
            this.step(4);
        } else if (!this.await(2, 1, member.slot)) {
            return;
        }
        this.runTurns(member, start);
    }

    private void runTurns(final Member member, final long start) throws Throwable {
        final Plan plan = this.plan;
        member.edgesMade += member.follows;
        final long planned = System.nanoTime();
        member.planNanos += planned - start;
        member.counts.end(CoreCounts.PLAN);
        final long idle = member.idleNanos;
        if (Record.ON && Record.now) {
            member.record.clock();
            member.record.mark();
        }
        if (this.before != null && member.slot == 0) {
            this.freeHeld();
        }
        if (TIME_TURNS && member.slot == 0) {
            plan.waitsBefore = Arrays.copyOf(plan.waits, this.size); // with several threads some of them can be too low by now
        }

        for (int segment = 0, from = 0; segment <= plan.fenceCount && this.failure == null; ++segment) {
            final int to = segment < plan.fenceCount ? plan.fences[segment] : this.size;
            if (!ORDER.isEmpty() || ALONE) {
                this.runAlone(from, to, member);
                from = to + 1;
                if (segment < plan.fenceCount) {
                    this.fence(segment, member);
                }
                continue;
            }
            if (member.slot == 0) {
                this.runLoud(to, member);
            }
            if (this.shares) {
                this.runShares(member);
            } else {
                this.runTogether(to, member);
            }
            from = to + 1;
            if (segment < plan.fenceCount) {
                this.fence(segment, member);
            }
        }
        if (member.slot == 0) {
            for (int place = this.size, end = place + this.tail; place < end && this.failure == null; ++place) {
                this.turn(place, member);
            }
        }
        member.runNanos += System.nanoTime() - planned - (member.idleNanos - idle);
        member.counts.end(CoreCounts.TURNS);
        if (Record.ON && Record.now) {
            member.record.clock();
        }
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

    private boolean await(final int step, final int pieces, final int slot) {
        final long start = Picture.start();
        while ((int)INTS.getAcquire(this.shared, DONE + step * LINE) < pieces) {
            if (this.failure != null) {
                return false;
            }
            if (slot == 0 || this.cards == null || !this.warming.next(slot)) {
                Thread.onSpinWait();
            }
        }
        Picture.end(Picture.Piece.PLAN_WAIT, step, start);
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

    // ---- the turns, each thread first its share

    /** For each member the first and the end of what is left of its share: it takes from the front, others from the back. */
    private long[] left = {};

    private void share() {
        if (this.left.length < (this.count + 1) * LINE) {
            this.left = new long[(this.count + 1) * LINE];
        }
        final Plan plan = this.plan;
        for (int i = 0, from = 0; i < this.count; ++i) {
            this.left[(i + 1) * LINE] = (long)from << 32 | plan.ends[i];
            from = plan.ends[i];
        }
        int nobody = 0;
        for (int i = 0; i < this.size; ++i) {
            nobody += plan.entities[i] == null ? 1 : 0;
        }
        this.shared[FINISHED] = nobody;
    }

    /**
     * All turns that wait for nobody, first those of the own share. Those that wait are run by whoever ends the last turn that they wait for. So no turn can be taken twice, and nobody has to
     * ask.
     */
    private void runShares(final Member member) throws Throwable {
        final int own = (member.slot + 1) * LINE;
        final long[] left = this.left;
        final boolean deep = this.plan.isDeep();
        for (;;) {
            if (deep) {
                for (int turn; (turn = this.pollRing()) >= 0; ) {
                    this.chain(turn, member);
                }
            }
            final long part = (long)LONGS.getOpaque(left, own);
            final int from = (int)(part >>> 32);
            final int end = (int)part;
            if (from >= end) {
                break;
            }
            // fewer at the end: nobody can take over what a slow core has already begun
            final int next = from + (this.cards == null || GUIDED && !isTried('b') && end - from < 4 ? 1 : GUIDED && !isTried('b') ? Math.min(BATCH, end - from >> 2) : Math.min(BATCH, end - from));
            if (LONGS.compareAndSet(left, own, part, (long)next << 32 | end)) {
                this.runPart(from, next, end, member);
            }
        }
        for (;;) {
            final int turn = this.pollRing();
            if (turn >= 0) {
                this.chain(turn, member);
                continue;
            }
            if (this.help(member)) {
                continue;
            }
            if (member.finished != 0) {
                INTS.getAndAdd(this.shared, FINISHED, member.finished);
                member.finished = 0;
            }
            if (!this.idle(this.size, member)) {
                return;
            }
        }
    }

    /** A few turns of whoever has the most left. */
    private boolean help(final Member member) throws Throwable {
        for (;;) {
            int most = 0;
            int whose = -1;
            long part = 0L;
            for (int i = 0; i < this.count; ++i) {
                final long other = (long)LONGS.getOpaque(this.left, (i + 1) * LINE);
                final int turns = (int)other - (int)(other >>> 32);
                if (turns > most) {
                    most = turns;
                    whose = i;
                    part = other;
                }
            }
            if (whose < 0) {
                return false;
            }
            final int end = (int)part;
            // the last ones one by one: what is claimed and has not begun nobody else can take, while threads stand idle
            final int from = end - Math.min(this.cards == null ? 1 : HELP, most + 3 >> 2);
            if (LONGS.compareAndSet(this.left, (whose + 1) * LINE, part, part & 0xFFFFFFFF00000000L | from)) {
                member.helped += end - from;
                this.runPart(from, end, end, member);
                return true;
            }
        }
    }

    private void runPart(final int from, final int to, final int end, final Member member) throws Throwable {
        final int[] run = this.plan.run;
        if (this.cards != null) {
            weft.entity.EntityAhead.readShare(this.plan.entities, run, from, to, end, from == member.expected);
            member.expected = to;
        }
        for (int i = from; i < to; ++i) {
            this.chain(run[i], member);
        }
    }

    // ---- loud turns

    /** Nanoseconds of the loud turns in this pass. Main thread. */
    private long loudNow;
    /** Calls of quiet turns, and those for which nobody was stopped at first. */
    private long served;
    private long servedBeside;
    /** How long the main thread has done things for others in this pass, and since when it does. */
    private long servedNow;
    private long servedSince;

    /** Main thread, between two turns: whether the member that this thread is waits in its turn for somebody else, who may stand at a call. */
    public boolean isHeldUp(final Here here) {
        for (int i = 1; i < this.count; ++i) {
            if (this.members[i].here == here) {
                return this.members[i].state == Member.WAIT;
            }
        }
        return false;
    }

    /** Main thread: whether the next loud turn is before this place and waits for nobody any more. */
    private boolean isLoudReady(final int to) {
        final LoudTurns loud = this.plan.loud;
        return loud.next < loud.count && loud.places[loud.next] < to && (int)INTS.getAcquire(this.plan.waits, loud.places[loud.next]) == 0;
    }

    /**
     * Main thread: all loud turns before this place, in the order of the list. While the next one has to wait for others it takes quiet ones, one at a time. It never waits for ever: what a loud turn waits
     * for comes before it in the list, so it is a quiet turn or a loud one that is over.
     */
    private void runLoud(final int to, final Member member) throws Throwable {
        final LoudTurns loud = this.plan.loud;
        while (loud.next < loud.count && loud.places[loud.next] < to && this.failure == null) {
            if (this.isLoudReady(to)) {
                final int turn = loud.places[loud.next++];
                INTS.setOpaque(this.plan.begun, turn, 1);
                this.chain(turn, member);
            } else if (!this.quietTurn(to, member)) {
                final long start = System.nanoTime();
                this.idle(to, member);
                this.loudWaitNanos += System.nanoTime() - start;
                ++this.loudWaits;
            }
        }
    }

    /** A single quiet turn before this place, if there is one that waits for nobody. */
    private boolean quietTurn(final int to, final Member member) throws Throwable {
        final int turn = this.pollRing();
        if (turn >= 0) {
            this.chain(turn, member);
            return true;
        }
        if (!this.shares) {
            final int from = (int)INTS.getOpaque(this.shared, SCAN);
            if (from >= to) {
                return false;
            }
            if (INTS.compareAndSet(this.shared, SCAN, from, from + 1)) {
                this.strip(from, from + 1, member);
            }
            return true;
        }
        final int own = (member.slot + 1) * LINE;
        for (long part; (int)((part = (long)LONGS.getOpaque(this.left, own)) >>> 32) < (int)part; ) {
            final int from = (int)(part >>> 32);
            if (LONGS.compareAndSet(this.left, own, part, (long)(from + 1) << 32 | (int)part)) {
                this.runPart(from, from + 1, (int)part, member);
                return true;
            }
        }
        return this.help(member);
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
                final Member.Ints leaders = this.members[leadersOf].leaders;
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
                // smaller and smaller, so that all threads are done at the same time. 100 players in strips of 32 were work for three threads
                final int end = from + Mth.clamp((to - from) / (this.count * 3), 1, STRIP);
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
        member.counts.end(CoreCounts.TURNS);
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
                    if (this.isLoudReady(to)) {
                        return true;
                    }
                    Lane.between(member.here);
                }
                Thread.onSpinWait();
            }
        } finally {
            Picture.end(Picture.Piece.IDLE, this.round.isOfPlayers() ? 1 : 0, start);
            if (Record.ON && Record.now) {
                member.record.event(Record.IDLE, 0, 0, start, System.nanoTime());
            }
            member.counts.end(CoreCounts.IDLE);
            member.idleNanos += System.nanoTime() - start;
        }
    }

    private boolean isEverybodyIdle() {
        for (int i = 0; i < this.count; ++i) {
            if (this.members[i].state != Member.REST) {
                return false;
            }
        }
        return true;
    }

    private String describeEnd(final int to) {
        final StringBuilder line = new StringBuilder("Turns are missing: ").append(INTS.getAcquire(this.shared, FINISHED)).append(" of ").append(to).append(" are done, segment ").append(this.segment)
            .append(" of ").append(this.plan.fenceCount).append(". Not begun:");
        for (int i = 0, left = 20; i < to && left > 0; ++i) {
            if (!this.plan.hasBegun(i)) {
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

    /** Takes a quiet turn that waits for nobody and that nobody has taken. */
    private boolean isFree(final int turn) {
        final Plan plan = this.plan;
        return plan.loud.how[turn] == LoudTurns.QUIET && (int)INTS.getAcquire(plan.waits, turn) == 0 && (int)INTS.getOpaque(plan.begun, turn) == 0 && INTS.compareAndSet(plan.begun, turn, 0, 1);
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
        final boolean shares = this.shares;
        for (int turn = first; turn >= 0; ) {
            this.turn(turn, member);
            ++member.finished;
            int follower = -1;
            for (int node = plan.followers[turn]; node != -1; node = plan.nextFollower(node)) {
                final int other = plan.followerTurn(node);
                if ((int)INTS.getAndAdd(plan.waits, other, -1) == 1 && other < to && (shares ? plan.loud.how[other] == LoudTurns.QUIET : this.isFree(other))) { // with shares nobody else can take it
                    if (follower < 0) {
                        follower = other;
                    } else {
                        final int place = (int)INTS.getAndAdd(this.shared, RING_TAIL, 1);
                        final boolean before = plan.isBefore(other, follower);
                        INTS.setRelease(this.ring, place, before ? follower : other);
                        follower = before ? other : follower;
                    }
                }
            }
            if (follower >= 0 && member.slot == 0 && this.isLoudReady(to)) { // that one first, nobody else can take it
                INTS.setRelease(this.ring, (int)INTS.getAndAdd(this.shared, RING_TAIL, 1), follower);
                return;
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
        final LoudTurns loud = plan.loud;
        for (int turn = from; turn < to; ++turn) {
            if (plan.waits[turn] == 0 && loud.how[turn] == LoudTurns.QUIET) {
                ready.add(turn);
            }
        }
        int ran = 0;
        for (boolean isLoud; (isLoud = this.isLoudReady(to)) || ready.size > 0; ) {
            final int index = this.shuffle.nextInt(ready.size + (isLoud ? 1 : 0));
            final int turn;
            if (index == ready.size) {
                turn = loud.places[loud.next++];
            } else {
                turn = ready.values[index];
                ready.values[index] = ready.values[--ready.size];
            }
            this.turn(turn, member);
            plan.begun[turn] = 1;
            ++ran;
            for (int node = plan.followers[turn]; node != -1; node = plan.nextFollower(node)) {
                final int other = plan.followerTurn(node);
                if (--plan.waits[other] == 0 && other < to && loud.how[other] == LoudTurns.QUIET) {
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
        final byte how = this.plan.loud.how[place];
        final long loud = how == LoudTurns.QUIET ? 0L : System.nanoTime();
        if (weft.area.Fault.ON && member.slot != 0) weft.area.Fault.inArea("team");
        if (member.slot == 0) {
            final boolean alone = how >= LoudTurns.ALONE;
            this.stays = alone;
            final long between = Record.ON && Record.now ? System.nanoTime() : 0L;
            Lane.between(here);
            if (between != 0L && System.nanoTime() - between > 500L) {
                member.record.event(Record.CALL, 0, 0, between, System.nanoTime());
            }
            this.stays = false;
            this.listen(null);
            if (alone) {
                this.stop(); // this one may touch everything without asking
                this.untilEnd = true;
            }
        } else {
            here.stamp -= Here.STAMPS;
        }
        if (entity == null) {
            return; // it was there when the pass began
        }
        final long start = TIME_TURNS || Record.ON ? System.nanoTime() : 0L;
        final long drawn = Picture.start();
        final boolean recorded = Record.ON && Record.now;
        if (recorded) {
            member.record.waited = here.waited;
            if (Record.TOUCHES) {
                member.record.begin(entity);
            }
        }
        this.begin(place, entity, member);
        final boolean checksOrder = Weft.VERIFY && this.plan == this.playerPlan && this.plan.fenceCount == 0;
        if (checksOrder) {
            this.playerPlan.checkOrder(place, this.isBefore);
        }
        here.turn.begin(entity, this.seed);
        final TapeStrip strip = here.turn.strip;
        final int sends = this.before == null ? place : place + 1;
        if (strip != null) {
            TapeStrips.begin(strip, sends);
        }
        try {
            this.round.turn(entity);
        } finally {
            if (strip != null) {
                TapeStrips.end(strip, sends);
            }
            here.turn.end();
            this.end(entity, member);
            if (here.speaks) {
                Lane.endAction(here);
            }
        }
        if (checksOrder) {
            this.playerPlan.isOver(place);
        }
        if (recorded) {
            final long end = System.nanoTime();
            if (Record.TOUCHES) {
                member.record.end(place, entity, this.plan, member.turnState, end - start);
            } else {
                member.record.event(Record.TURN, place, Record.typeOf(entity), start, end);
                if (here.waited != member.record.waited) {
                    member.record.event(Record.LANE, place, 0, start, start + here.waited - member.record.waited);
                }
            }
        }
        if (drawn != 0L) {
            Picture.end(Picture.Piece.TURN, Picture.turn(place, entity), drawn);
        }
        if (loud != 0L) {
            final long nanos = System.nanoTime() - loud;
            this.loudNow += nanos;
            ++this.loudTurns;
            if (how >= LoudTurns.ALONE) {
                ++this.aloneTurns;
                this.aloneNanos += nanos;
            }
        }
        if (TIME_TURNS) {
            this.turnNanos[place] = (int)(System.nanoTime() - start);
            this.turnStart[place] = start;
            this.turnMember[place] = (byte)member.slot;
        }
    }

    private void begin(final int place, final Entity entity, final Member member) {
        if (member.state != Member.RUN || this.stopped || member.heard != this.heard) {
            this.goOn(member);
        }
        ++member.ran;
        member.counts.turn();
        member.place = place;
        this.plan.begins(place, member);
        final Cards cards = this.cards;
        if (cards != null) {
            entity.weft$cards = null; // nobody has to report what the turn itself writes
        }
        member.born = member.scheduled = 0;
        final Kind kind = this.plan.kinds[place];
        member.turnState = this.plan.stateOf(place);
        if (member.seenChanges != this.changed) {
            this.catchUp(member);
        }
        final AABB box = entity.getBoundingBox();
        final Vec3 way = entity.getDeltaMovement();
        final double x = kind.reach + Math.abs(way.x);
        final double y = kind.reach + Math.abs(way.y);
        final double z = kind.reach + Math.abs(way.z);
        member.nearMinX = (member.minX = box.minX) - x;
        member.nearMinY = (member.minY = box.minY) - y;
        member.nearMinZ = (member.minZ = box.minZ) - z;
        member.nearMaxX = (member.maxX = box.maxX) + x;
        member.nearMaxY = (member.maxY = box.maxY) + y;
        member.nearMaxZ = (member.maxZ = box.maxZ) + z;
        member.runs(place);
        if (Weft.VERIFY || CHECK) {
            member.beside = this.isBefore;
        }
        this.holdOwn(member, entity);
        if (entity.isVehicle()) {
            for (final Entity rider : entity.getIndirectPassengers()) {
                this.hold(member, rider); // and its card is read again before the next plan: it can get off in this turn, and then nobody writes it at the end
            }
        }
    }

    private void end(final Entity entity, final Member member) {
        final Cards cards = this.cards;
        if (cards != null) {
            this.writeCard(cards, entity);
            if (entity.isVehicle()) {
                for (final Entity rider : entity.getIndirectPassengers()) {
                    this.writeCard(cards, rider);
                }
            }
        }
        for (int i = member.heldCount - 1; i >= 0; --i) {
            member.held[i].weft$writer = null;
            HOLDER.setRelease(member.held[i], numberOf(member.heldBefore[i]));
            member.held[i] = null;
            member.heldBefore[i] = null;
        }
        member.heldCount = 0;
        if (member.holdsOwn) {
            member.holdsOwn = false;
            entity.weft$writer = null;
            HOLDER.setRelease(entity, 0);
        }
        if (member.hasRight) {
            member.hasRight = false;
            this.right = null;
        }
        member.over();
    }

    private void writeCard(final Cards cards, final Entity entity) {
        final int place = cards.placeOf(entity); // not the plan's: that does not know who came after it was made
        if (place >= 0 && !entity.isRemoved()) {
            cards.write(entity, place);
        }
    }

    /** Between two turns. Whoever stops the others writes that first and looks at the state then, a member the other way round. */
    private void goOn(final Member member) {
        for (;;) {
            member.state = Member.RUN;
            if (member.slot == 0) {
                member.heard = this.heard;
                return;
            } else if (!this.stopped) {
                this.hears(member);
                return;
            }
            member.state = Member.REST;
            final long start = System.nanoTime();
            for (int i = 1; this.stopped; ++i) {
                if ((i & 1023) != 0 || System.nanoTime() - start < REST_NANOS) {
                    Thread.onSpinWait();
                } else {
                    member.sleeps = true;
                    this.asleep.incrementAndGet();
                    if (this.stopped) {
                        weft.engine.Nap.untilWoken(this);
                    }
                    this.asleep.decrementAndGet();
                    member.sleeps = false;
                }
            }
            Picture.end(Picture.Piece.REST, 0, Picture.start() == 0L ? 0L : start);
            final long rested = System.nanoTime() - start;
            if (Record.ON && Record.now) {
                member.record.event(Record.REST, 0, 0, start, start + rested);
            }
            member.restNanos += rested;
            member.idleNanos += rested;
        }
    }

    private void hears(final Member member) {
        final int heard = this.heard;
        if (member.heard != heard) {
            member.heard = heard;
            TurnState.now().foreignCode();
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
        final long start = this.stoppedAt = System.nanoTime();
        ++this.stops;
        this.awaitAll();
        Picture.end(Picture.Piece.STOP, 0, Picture.start() == 0L ? 0L : start);
        this.stopNanos += System.nanoTime() - start;
    }

    private void awaitAll() {
        for (int i = 1; i < this.count; ++i) {
            final Member member = this.members[i];
            for (int tries = 0; member.state == Member.RUN || member.state == Member.WAIT && !this.stands(member); ++tries) {
                if ((tries & 1023) == 1023) {
                    if (weft.area.Standstill.mustGo()) {
                        return;
                    }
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
            ++this.heard;
            this.untilEnd = false;
            this.stopped = false;
            if (this.asleep.get() != 0) { // first they write that they sleep and then they look at the field above, and here it is the other way round
                this.wakeAll();
            }
            this.stoppedNanos += System.nanoTime() - this.stoppedAt;
        }
    }

    private void wakeAll() {
        for (int i = 1; i < this.count; ++i) {
            final Member member = this.members[i];
            final Here here = member.here;
            if (member.sleeps && here != null) {
                LockSupport.unpark(here.thread);
            }
        }
    }

    /** The main thread is between two turns. */
    public static void over() {
        if (isRunning() && !TEAM.stays) {
            TEAM.go();
        }
    }

    public boolean isStopped() {
        return this.stopped;
    }

    /**
     * The main thread does something for a member that stands at a call, between two turns of its own. Nobody else runs until {@link #go}, but if it is only listeners the others go on as in
     * {@link #beforeListeners}.
     */
    public void beforeCall(final Here caller, final boolean onlyListeners) {
        ++this.served;
        this.servedSince = System.nanoTime();
        if (onlyListeners && !this.stopped && !this.isBefore && this.listening == null && this.plan.loud.boxCalls) {
            ++this.servedBeside;
            this.listen(caller.turn.member);
        } else {
            this.stop();
        }
    }

    /** Main thread: whether everybody rests for listeners. Whoever does something else in the middle of them has to leave it like that. */
    public boolean isWide() {
        return this.stopped && this.listening != null;
    }

    /** After {@link #isWide}: the member that stood at a call in the middle of listeners has gone on. Returns when it rests too. */
    public void restAgain() {
        this.awaitAll();
    }

    /** So often listeners may ask for something that is looked up, see {@link weft.lane.Held}. Whoever reads a whole field of blocks has them all stand still. */
    private static final int MOST_BESIDE = 24;
    private int asksBeside;

    /** Main thread: whether listeners run beside the others, and may ask once more for something that is no entity of theirs. */
    public boolean isBeside() {
        return this.listening != null && !this.stopped && this.asksBeside++ < MOST_BESIDE;
    }

    /** Main thread, in listeners beside the others: they are about to look at blocks. Whoever writes one needs the right, so nobody does until they are done. */
    public void looksAtBlocks(final Here here) {
        final Member member = here.turn.member;
        this.takeRight(member);
        member.looked = true;
    }

    private void listen(@Nullable final Member member) {
        if (this.listening != member) {
            if (this.listening != null) {
                this.listening.looked = false;
            }
            this.asksBeside = 0;
            synchronized (this.standing) {
                this.listening = member;
            }
            this.listenedAt = System.nanoTime();
        }
    }

    /** Main thread: listeners are about to run in its own turn. */
    public void beforeListeners(final Here here) {
        if (isBeforeTurns(here)) {
            this.stopBefore();
            return;
        }
        final Member member = here.turn.member;
        if (this.stopped || member == null || member.here != here || member.running < 0) {
            return;
        }
        ++member.calls;
        ++this.loudListeners;
        if (this.cards != null) {
            this.plan.kinds[member.place].calls();
        }
        if (this.plan.loud.box) {
            this.listen(member);
            return;
        }
        this.stopInTurn(member);
    }

    /**
     * Main thread: something of this area is asked for. If listeners do that beside the others, and it is nothing that the turn may touch anyway, nobody else runs until they are done.
     *
     * @param entity null if it is not an entity
     */
    public void reached(final Here here, @Nullable final Entity entity) {
        if (this.listening != null && !this.stopped && !this.mayTouch(here, entity)) {
            this.stopInListeners(here.turn.member);
        }
    }

    /** What the listeners have seen has to stay as it is. So who waits for this turn does not go on as in {@link #stopInTurn}: he stands still where he is. */
    private void stopInListeners(final Member member) {
        ++this.wideListeners;
        final boolean hadRight = member.hasRight && !member.looked;
        if (hadRight) {
            this.giveRight(member); // somebody may stand before it, and what is written with it the listeners have not asked for yet
        }
        this.stop();
        if (hadRight) {
            this.takeRight(member);
        }
    }

    /** For whom this one still waits. Under the lock of {@link #standing}. */
    @Nullable
    private static Member awaited(final Member member) {
        final Member other = member.waitsFor;
        return other != null && other.turns == member.waitsTurn ? other : null;
    }

    /** Whether this one waits in its turn for somebody who goes on only when the main thread lets him: at a call, or in whose turn it runs listeners, or for the right that these keep. */
    private boolean stands(final Member member) {
        final boolean box = this.plan.loud.box;
        if (!box && !this.isBefore) {
            return false; // at a call others take what he has, and go on
        }
        final boolean isKept = this.isBefore || this.listening != null && this.listening.looked && this.right == this.listening;
        synchronized (this.standing) {
            for (Member next = member; next != null; next = awaited(next)) {
                if (isKept && next.waitsRight || box && next != member && (next == this.listening || next.slot != 0 && next.state == Member.CALL)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void stopInTurn(final Member member) {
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

    /** Main thread: the listeners in its own turn are done, and the rest of the turn is like that of any other member. Whether the others go on. */
    public boolean afterListeners(final Here here) {
        this.listened();
        if (!this.stopped || this.untilEnd || !this.plan.loud.on || !this.isOwnTurn(here)) {
            return false;
        }
        this.go();
        return true;
    }

    private void listened() {
        if (this.listening != null) {
            this.listen(null);
            if (!this.stopped) {
                ++this.heard;
            }
        }
    }

    private boolean isOwnTurn(final Here here) {
        final Member member = here.turn.member;
        return member != null && member.here == here && member.running >= 0;
    }

    /** Main thread, in the middle of its own turn: nobody else runs until that is over, whatever it is about to do. In listeners until these are done. */
    public void rest(final Here here) {
        if (isBeforeTurns(here)) {
            this.stopBefore();
            return;
        }
        if (!this.isOwnTurn(here)) {
            if (this.listening != null && !this.stopped) {
                this.stopInListeners(this.listening); // for another member
            }
            return;
        }
        if (this.stopped) {
            // they stand already
        } else if (this.listening != null) {
            this.stopInListeners(here.turn.member);
        } else {
            this.stopInTurn(here.turn.member);
        }
        this.untilEnd |= !Lane.isInListeners();
    }

    /**
     * Main thread, in listeners: whether this belongs to what the turn may write by the plan, or has touched, so that no other turn does at the same time. If so, it is held until the turn is over.
     * Not for an entity of a plugin: its methods go around the gates.
     */
    public boolean mayTouch(final Here here, @Nullable final Entity entity) {
        final Member member = here.turn.member;
        if (entity == null || member == null || member.running < 0) {
            return false;
        } else if (entity == here.turn.entity || has(member, entity)) {
            return true;
        }
        final int place = this.plan.placeOf(entity);
        if (place < 0 ? Kind.of(entity).ofPlugin || !this.plan.mayWrite(member.place, entity) && !isUnborn(entity) : this.plan.kinds[place].ofPlugin || !this.plan.mayWrite(member.place, place)) {
            return false;
        }
        return this.listening == null || this.stopped || this.holdBeside(member, entity);
    }

    /** Whether it has never been in a world: then only who makes it knows it. */
    private static boolean isUnborn(final Entity entity) {
        return !entity.valid && !entity.isRemoved() && entity.weft$area == null && Held.SWITCH.on();
    }

    /**
     * Main thread, in listeners: as {@link #hold}, but it takes nothing from somebody who stands, because he could go on before this turn is over.
     *
     * @return false if whoever has it does not go on before these listeners are done
     */
    private boolean holdBeside(final Member member, final Entity entity) {
        for (Member before; (before = this.take(member, entity)) != member; ) {
            if (before == null) {
                this.holds(member, entity, null);
                return true;
            } else if (!this.awaitBeside(member, before)) {
                return false;
            }
        }
        return true;
    }

    private boolean awaitBeside(final Member member, final Member other) {
        final int turn = other.turns;
        if (other.running < 0) {
            return true;
        }
        final long start = System.nanoTime();
        ++member.waits;
        final boolean hadRight = member.hasRight && !member.looked;
        if (hadRight) {
            this.giveRight(member);
        }
        boolean ended;
        for (int tries = 0; !(ended = other.turns != turn); ++tries) {
            final int state = other.state; // who waits for a right that is kept stands as well, so this can not go on for ever
            if (state == Member.CALL || state == Member.WAIT && this.stands(other)) {
                break;
            }
            this.pause(tries, start, member);
        }
        member.waitNanos += System.nanoTime() - start;
        if (hadRight) {
            this.takeRight(member);
        }
        return ended;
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

    /** Main thread, after {@link #beforeCall}: this one goes on, so nobody may touch what it has any more. */
    public void returned(final Here here) {
        this.servedNow += System.nanoTime() - this.servedSince;
        if (this.listening == here.turn.member) {
            this.listened();
        }
        if (this.cards != null) {
            this.plan.kinds[here.turn.member.place].calls();
        }
        here.turn.member.state = Member.RUN;
    }

    public void afterCall(final Here here) {
        final Member member = here.turn.member;
        member.state = Member.RUN;
        this.hears(member);
        if (member.hadRight) {
            this.takeRight(member);
        }
    }

    /** Instead of {@link #afterCall}: its turn ends with an exception, see {@link weft.area.Standstill}. Nobody gives it the right again, it waits for nothing. */
    public void leaveCall(final Here here) {
        here.turn.member.state = Member.RUN;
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
            final boolean says = member.slot != 0 && member.state == Member.RUN; // not if the main thread takes it for one that stands at a call
            if (says) {
                member.waitsRight = true;
                member.state = Member.WAIT;
            }
            for (int tries = 0; this.right != null || !RIGHT.compareAndSet(this, (Member)null, member); ++tries) {
                this.pause(tries, start, member);
            }
            if (says) {
                member.state = Member.RUN;
                member.waitsRight = false;
                this.hears(member);
            }
            Picture.end(Picture.Piece.RIGHT, 0, Picture.start() == 0L ? 0L : start);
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
        final long now = System.nanoTime();
        if (now - start > PATIENCE_NANOS && this.listening == null && !this.isBefore && now - this.listenedAt > PATIENCE_NANOS) { // listeners may take as long as they like
            // somebody holds a lock that the one it waits for wants, or an endless turn. Without the server thread nothing would go on
            LOGGER.error("[weft-team] {} waits for {} s, the write right is with {}", member, PATIENCE_NANOS / 1_000_000_000L, this.right);
            throw new IllegalStateException("A turn of a team waits forever: " + member);
        }
    }

    private static final java.util.concurrent.atomic.AtomicInteger UNASKED = new java.util.concurrent.atomic.AtomicInteger();

    /** For the check: a list of entities changes. While several threads have turns only the one with the right may do that, or the main thread when all others rest. */
    public static void checkRight(final Entity entity) {
        if (!CHECK || !running) { // a plan that is made ahead only reads the cards, and hears of whoever leaves
            return;
        }
        final Member member = Here.now().turn.member;
        if ((member != null && member.hasRight && TEAM.right == member || (TEAM.stopped || TEAM.isBefore) && !Here.now().ofAreaThread) || UNASKED.getAndIncrement() > 20) {
            return;
        }
        LOGGER.error("[weft-team] Nobody has asked for the list, member {}, turn of {}, right {}, stopped {}, count {}: {}", member == null ? -1 : member.slot, Here.now().turn.entity, TEAM.right,
            TEAM.stopped, TEAM.count, entity, new Throwable());
    }

    private void giveRight(final Member member) {
        member.hasRight = false;
        this.right = null;
    }

    // ---- other entities

    // who has an entity is a number in it, see Member.running: 0 is nobody

    private static int numberOf(@Nullable final Member member) {
        return member == null ? 0 : member.slot + 1;
    }

    private static boolean has(final Member member, final Entity entity) {
        return (int)HOLDER.getOpaque(entity) == member.slot + 1;
    }

    /** @return who has it already, or null: then this one has it now */
    @Nullable
    private Member take(final Member member, final Entity entity) {
        final int before = (int)HOLDER.compareAndExchange(entity, 0, member.slot + 1);
        return before == 0 ? null : this.members[before - 1];
    }

    /** Whoever has it and is not this member, or null. */
    @Nullable
    private Member otherWith(final Member member, final Entity entity) {
        final int number = (int)HOLDER.getAcquire(entity);
        return number == 0 || number == member.slot + 1 ? null : this.members[number - 1];
    }

    /** The one whose turn begins. Nearly always nobody has it, and it needs no place in the list. */
    private void holdOwn(final Member member, final Entity entity) {
        if ((int)HOLDER.compareAndExchange(entity, 0, member.slot + 1) == 0) {
            if (entity.weft$cards != null) {
                Cards.stale(entity); // in the pass of the players: the gate does not ask any more
            }
            entity.weft$writer = member.here.thread;
            member.holdsOwn = true;
        } else {
            this.hold(member, entity);
        }
    }

    /** Until the turn is over nobody else writes this entity. */
    private void hold(final Member member, final Entity entity) {
        Member before;
        for (;;) {
            before = this.take(member, entity);
            if (before == null) {
                break;
            } else if (before == member) {
                return;
            }
            if (!this.awaitEnd(member, before) && HOLDER.compareAndSet(entity, numberOf(before), numberOf(member))) {
                break; // it stands until this turn is over
            }
        }
        this.holds(member, entity, before);
    }

    private void holds(final Member member, final Entity entity, @Nullable final Member before) {
        final int count = member.heldCount;
        if (count == member.held.length) {
            member.held = Arrays.copyOf(member.held, count * 2);
            member.heldBefore = Arrays.copyOf(member.heldBefore, count * 2);
        }
        if (entity.weft$cards != null) {
            Cards.stale(entity); // the gate does not ask any more
        }
        entity.weft$writer = member.here.thread; // not the main thread if it does something for this member: its own turns go on asking
        member.held[count] = entity;
        member.heldBefore[count] = before;
        ++member.heldCount;
    }

    /** @return false if the turn of the other one does not go on before that of this one is over */
    private boolean awaitEnd(final Member member, final Member other) {
        final int turn = other.turns;
        if (other.running < 0) {
            return true;
        }
        final boolean box = this.plan.loud.box;
        synchronized (this.standing) {
            for (Member next = other; next != null && next != this.listening; next = awaited(next)) { // these listeners will find that this one stands
                if (next == member) {
                    return false;
                }
            }
            member.waitsFor = other;
            member.waitsTurn = turn;
        }
        final long start = System.nanoTime();
        ++member.waits;
        final boolean hadRight = member.hasRight;
        if (hadRight) {
            this.giveRight(member);
        }
        member.state = Member.WAIT;
        boolean ended;
        for (int tries = 0; !(ended = other.turns != turn); ++tries) {
            final int state = other.state;
            if (state == Member.CALL && (!box || member.slot == 0 || other.slot == 0) || box && member.slot == 0 && state == Member.WAIT && this.stands(other)) {
                break; // what it waits for comes from the main thread, and that is in the middle of a turn. With the box rule others wait: at a call it may go on beside them
            }
            this.pause(tries, start, member);
        }
        synchronized (this.standing) {
            member.waitsFor = null;
        }
        member.state = Member.RUN;
        if (member.slot != 0) {
            this.hears(member); // listeners may have run meanwhile, and have changed anything
        }
        Picture.end(Picture.Piece.HOLDER, 0, Picture.start() == 0L ? 0L : start);
        member.waitNanos += System.nanoTime() - start;
        if (hadRight) {
            this.takeRight(member);
        }
        return ended;
    }

    // ---- what the gates say

    /**
     * The member whose turn this is, or null if there is nothing to ask: between two turns, and on the main thread while nobody else runs. The others go on asking after {@link #stop}: the
     * main thread says first that they shall rest and waits for the ends of their turns then, and until there two of them can still want the same list.
     */
    @Nullable
    private Member turnOf(final Here here) {
        return here.turn.entity == null || this.stopped && !here.ofAreaThread ? null : here.turn.member;
    }

    @Override
    public void outside(final Here here, final Cause cause, @Nullable final BlockPos pos) {
        if (Record.TOUCHES && Record.now && here.turn.member != null && here.turn.member.running >= 0) {
            here.turn.member.record.touch('o', cause + (pos == null ? "" : "@" + (pos.getX() >> 4) + "," + (pos.getZ() >> 4)));
        }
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
        if (Record.TOUCHES && Record.now && here.turn.member != null && here.turn.member.running >= 0) {
            here.turn.member.record.touch('c', entity.getId());
        }
        final Member member = this.turnOf(here);
        if (member != null) {
            this.takeRight(member);
            if (entity != here.turn.entity && this.plan.placeOf(entity) < 0 && (int)HOLDER.getOpaque(entity) == 0) {
                // it is new: others find it from now on, but this turn is not done with it
                if (this.listening == null || here.ofAreaThread) {
                    this.hold(member, entity);
                } else if (!this.holdBeside(member, entity)) {
                    this.stopInListeners(member);
                }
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
            LOGGER.info("[weft-team] tick {}: {} {} touches {} {}, made in turn {}", net.minecraft.server.MinecraftServer.currentTick, this.plan.kinds[member.place].name(), member.place, entity.getClass().getSimpleName(),
                entity.getId(), parent);
        }
    }

    @Override
    public void writes(final Here here, final Entity entity, final Cause cause) {
        if (Record.TOUCHES && Record.now && here.turn.member != null && here.turn.member.running >= 0 && here.turn.entity != entity) {
            here.turn.member.record.touch('w', entity.getId() + ":" + cause + ":" + entity.getClass().getSimpleName() + ":" + entity.getX() + "," + entity.getY() + "," + entity.getZ());
        }
        final Member member = this.turnOf(here);
        if (member == null || entity == here.turn.entity || has(member, entity)) {
            if (this.isBefore && !here.ofAreaThread) {
                this.checkBefore(entity);
            }
            return;
        }
        if ((Weft.VERIFY || CHECK) && member.beside) {
            this.touchedBeside.add(entity);
            weft.Verify.check("crowd.blocks", !this.touchedBefore.contains(entity), () -> here.turn.entity + " touches " + entity + ", which a block entity has touched in this tick");
        }
        if (!here.ofAreaThread && this.listening != null) {
            this.reached(here, entity);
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
        final boolean over = this.plan.hasBegun(place);
        return over != place < member.place;
    }

    private void hole(final Member member, final String what, final int place) {
        final String line = this.plan.kinds[member.place].name() + Kind.stateName(member.turnState) + " " + what + " " + this.plan.kinds[place].name();
        synchronized (this.holes) {
            this.holes.merge(line, 1, Integer::sum);
        }
    }

    @Override
    public void looksAt(final Here here, final Entity entity) {
        if (Record.TOUCHES && Record.now && here.turn.member != null && here.turn.member.running >= 0 && here.turn.entity != entity) {
            here.turn.member.record.touch('l', entity.getId());
        }
        final Member member = this.turnOf(here);
        if (member == null || entity == here.turn.entity || entity instanceof Player) {
            return;
        }
        if (!here.ofAreaThread && this.listening != null) {
            this.reached(here, entity);
            return;
        }
        final int place = this.plan.placeOf(entity);
        if (place < 0) {
            final Member parent = this.otherWith(member, entity);
            if (parent != null) {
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
        final Member other = this.otherWith(member, entity);
        if (other != null) {
            this.awaitEnd(member, other);
        }
    }

    /** For the next passes. Who rides ticks in the turn of its vehicle: it can have been any of them, and in the plan each has its own ranges. */
    private void learn(final Member member, @Nullable final Object type, final double range, final double high) {
        learn(member, this.plan.kinds[member.place], member.turnState, type, range, high);
        final Entity turn = member.entity();
        if (turn != null && turn.isVehicle()) {
            for (final Entity rider : turn.getIndirectPassengers()) {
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
        if (Record.TOUCHES && Record.now && here.turn.member != null && here.turn.member.running >= 0) {
            here.turn.member.record.searches(type, box);
        }
        final Member member = this.turnOf(here);
        if (member != null && !member.isNear(box) && !Interests.isForPlayers(type)) {
            if (!here.ofAreaThread && this.listening != null) {
                this.reached(here, null);
                return;
            }
            this.searchesFar(member, type, box);
        }
    }

    private void searchesFar(final Member member, final Object type, final AABB box) {
        final double range = Math.max(Math.max(member.minX - box.minX, box.maxX - member.maxX), Math.max(member.minZ - box.minZ, box.maxZ - member.maxZ));
        final double high = Math.max(member.minY - box.minY, box.maxY - member.maxY);
        final Kind kind = this.plan.kinds[member.place];
        final int state = member.turnState;
        final int interest = Interests.indexOf(type);
        if (interest < 0 || (kind.wants[state] & 1L << interest) == 0L || range > kind.range[state * Interests.MOST + interest] || high > kind.high[state * Interests.MOST + interest]) {
            ++member.wide;
            if (range <= 128.0) {
                this.learn(member, type, range, high);
            }
            for (int i = 0; i < this.count; ++i) {
                final Member other = this.members[i];
                final int place = other.running;
                if (other == member || place < 0) {
                    continue;
                }
                final Entity running = this.plan.entities[place]; // null: it has just left the list, and its turn is not over
                if (running == null || Interests.covers(type, running) && running.getBoundingBox().intersects(box)) {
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
        if (Record.TOUCHES && Record.now && here.turn.member != null && here.turn.member.running >= 0) {
            here.turn.member.record.asked(box);
        }
        // Nobody was there when it was asked. Whoever is near enough to come there is in the plan.
    }

    @Override
    public void looksAtPoints(final Here here) {
        if (Record.TOUCHES && Record.now && here.turn.member != null && here.turn.member.running >= 0) {
            here.turn.member.record.touch('p', "");
        }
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
        long again = 0L, helped = 0L, asked = 0L;
        long ran = 0L, plan = 0L, run = 0L, idle = 0L, wait = 0L, uses = 0L, edges = 0L, contacts = 0L, swaps = 0L, looks = 0L, wide = 0L, newborns = 0L, waits = 0L, rights = 0L, rightWaits = 0L,
            calls = 0L;
        for (final Member member : this.members) {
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
            again += member.again;
            helped += member.helped;
            asked += member.asked;
            member.again = member.helped = member.asked = 0L;
            member.newborns = 0L;
            waits += member.waits;
            rights += member.rights;
            rightWaits += member.rightWaits;
            calls += member.calls;
            this.workBefore = 0L;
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
        lines.add(String.format(Locale.ROOT, "%.1f %% of the turns on the same thread as before, %.1f %% taken over, cards up to date in %.1f us, %.1f entities asked for the plan", again * 100.0 / turns, helped * 100.0 / turns,
            this.cardNanos / passes / 1e3, asked / passes));
        lines.add(this.ahead.describe());
        long rested = 0L;
        for (final Member member : this.members) {
            rested += member.restNanos;
            member.restNanos = 0L;
        }
        lines.add(String.format(Locale.ROOT, "loud turns %.1f of a pass, %.1f us, of them alone %.1f, %.1f us; listeners in the main thread's turns %.2f, everybody has to rest for %.2f of them; it has waited for the next one %.2f times, %.1f us; stops %.2f, %.1f us until all stand, %.1f us until they go on, the others have rested %.1f us together",
            this.loudTurns / passes, this.loudNanos / passes / 1e3, this.aloneTurns / passes, this.aloneNanos / passes / 1e3, this.loudListeners / passes, (this.plan.loud.box ? this.wideListeners : this.loudListeners) / passes, this.loudWaits / passes, this.loudWaitNanos / passes / 1e3, this.stops / passes, this.stopNanos / passes / 1e3,
            this.stoppedNanos / passes / 1e3, rested / passes / 1e3));
        if (this.befores != 0L) {
            final double times = this.befores;
            lines.add(String.format(Locale.ROOT, "block entities beside the second halves: %d passes, %.1f us each, %.1f players wait for them, %.2f listeners; %d times with the packets of the entities, %.1f us each",
                this.befores, this.beforeNanos / times / 1e3, this.heldTurns / times, this.heardInAll / times, this.kept, this.keptNanos / Math.max(1.0, this.kept) / 1e3));
            this.befores = this.beforeNanos = this.heldTurns = this.heardInAll = this.kept = this.keptNanos = 0L;
        }
        lines.add(String.format(Locale.ROOT, "calls of quiet turns %.2f of a pass, of them %.2f beside the others", this.served / passes, this.servedBeside / passes));
        this.served = this.servedBeside = 0L;
        this.aloneTurns = this.aloneNanos = this.loudTurns = this.loudNanos = this.loudListeners = this.wideListeners = this.loudWaits = this.loudWaitNanos = this.stops = this.stopNanos = this.stoppedNanos = 0L;
        this.cardNanos = 0L;
        for (int kind = 0; kind < 2; ++kind) {
            for (int threads = 0; threads <= MOST_COUNTED; ++threads) {
                final long[] sums = this.sumsOf[kind][threads];
                if (sums[0] != 0L) {
                    final double us = sums[0] * 1e3;
                    lines.add(String.format(Locale.ROOT, "%s on %d threads: %d passes, %.0f turns each, %.1f us on the clock, all threads: plan %.1f, turns %.1f, idle %.1f us%s",
                        (ROTATE != null && threads < ROTATE.length ? ROTATE[threads] + " " : "") + (kind == 0 ? "entities" : "players"), ROTATE != null && threads < ROTATE.length ? Integer.parseInt(ROTATE[threads].replaceAll("[a-z]", "")) : threads, sums[0], sums[1] / (double)sums[0], sums[2] / us, sums[3] / us, sums[4] / us, sums[5] / us, this.medians(kind, threads)));
                    if (kind == 0 && threads > 0) {
                        final StringBuilder line = new StringBuilder("  main thread:");
                        for (int step = 0; step < STEPS; ++step) {
                            line.append(String.format(Locale.ROOT, " %s %.1f", STEP_NAMES[step], this.stepsOf[threads][step] / sums[0] / 1e3));
                            this.stepsOf[threads][step] = 0L;
                        }
                        lines.add(line.append(" us").toString());
                    }
                    if (CoreCounts.ON) {
                        lines.add("  per turn: " + CoreCounts.describe(this.countsOf[kind][threads], sums[0], sums[1]));
                        Arrays.fill(this.countsOf[kind][threads], 0L);
                    }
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
        lines.add(TrackerPass.report());
        lines.add(ChunkSends.report());
        lines.add(weft.world.LoaderPass.report());
        final String callers = PlayerCalls.report();
        if (callers != null) {
            lines.add(callers);
        }
        this.logged = 0;
        this.passNanos = 0L;
        this.fencesSeen = 0L;
        this.contactsBefore = 0L;
        return lines;
    }

    @SuppressWarnings("unchecked")
    static <T extends Throwable> T unchecked(final Throwable thrown) throws T {
        throw (T)thrown;
    }
}
