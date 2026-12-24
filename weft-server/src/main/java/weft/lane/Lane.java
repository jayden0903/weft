package weft.lane;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.slf4j.Logger;
import weft.area.Area;
import weft.area.Areas;
import weft.area.Cause;
import weft.area.Crew;
import weft.area.Here;
import weft.engine.WeftAbort;
import weft.state.Shared;
import weft.state.TurnState;
import weft.team.Team;
import weft.turn.Turn;

/**
 * The one place where code of plugins runs: the server thread, one piece at a time. An area thread whose turn comes to an event stands still there and
 * lets the main thread do it, a <b>lane turn</b>.
 *
 * <table>
 * <caption>Who calls what</caption>
 * <tr><td>area thread</td><td>{@link #call(Here, Event)}, {@link #call(Here, Runnable)}, {@link #ask}, {@link #foreign}: the main thread does it, and the call returns when it is done</td></tr>
 * <tr><td>main thread</td><td>{@link #reach(Area) reach}: before it touches anything that is not its own, because of a listener, a task, or the chunk system beside the areas.
 * {@link #serve}: does what area threads are waiting for. {@link #serveUntil}: nothing else until the areas are done</td></tr>
 * <tr><td>both</td><td>{@link #between}: between two turns</td></tr>
 * <tr><td>server code that may run on any of them</td><td>{@link #isCall()} and {@link #isForeign}: one read of a static as long as the main thread is alone</td></tr>
 * </table>
 *
 * <p><b>Until when a reached area rests.</b> Until the lane turn is over: that of a caller when his call returns, one of the main thread's own turns in
 * {@link #between}, the listeners of an event that the main thread calls itself in {@link #close}, anything else it does in {@link #over}. Nobody has to give an area back.</p>
 *
 * <p><b>Why nothing can lock up.</b></p>
 * <ol>
 * <li>At a call a thread holds no lock ({@link Locks}).</li>
 * <li>Main is the only one that waits for areas. It waits for a turn that runs, and such a turn ends or comes to a call without main. Main runs no turn of its own meanwhile.</li>
 * <li>A {@link Loan} is the same with two areas: main waits until the turn that has borrowed is over, and does what this turn calls for meanwhile, whoever else is waiting. The turn itself waits for
 * nothing but that.</li>
 * </ol>
 * <p>A circle would need two that wait for each other. An area thread waits for main only at a call or at rest, and both count as at rest.</p>
 *
 * <p>While the main thread does everything itself, {@code call} and {@code foreign} just do it, and {@code reach} finds everybody at rest.</p>
 */
public final class Lane {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** How long a caller looks for his answer before he sleeps. It takes 5 to 10 us to wake him. */
    private static final long SPIN_NANOS = Long.getLong("weft.lane.spinMicros", 20L) * 1_000L;
    /** How long main looks for the next call or for the end of the areas before it sleeps. */
    private static final long MAIN_SPIN_NANOS = Long.getLong("weft.lane.mainSpinMicros", 200L) * 1_000L;
    /** Calls that follow each other faster than this are waited for: a turn of an entity takes longer, and the caller would have to wait for its end. */
    private static final long LINGER_NANOS = Long.getLong("weft.lane.lingerNanos", 3_000L);
    private static final int LINGER_AFTER = 3;
    /** A box over more cells than this reaches the whole level. */
    private static final int MANY_CELLS = 256;

    /** What area threads wait for, the newest first. */
    private static final AtomicReference<Call> CALLS = new AtomicReference<>();
    /** The main thread sleeps, or is about to. */
    private static volatile boolean mainSleeps;
    @Nullable
    private static volatile Thread main;

    // Main thread only
    /** The areas that rest for this lane turn, and before {@link #floor} those of the one around it. */
    private static final List<Area> REACHED = new ArrayList<>();
    private static int floor;
    /** Listeners run, or something else that an area thread has called for. */
    private static boolean inLane;
    /** All areas rest already, until the first of them is released. A plugin that uses classes of the server asks for it thousands of times in a tick. Main thread only. */
    private static boolean everything;
    /** What the main thread does for others just now, the innermost one. */
    @Nullable
    private static Call serving;
    /** Grows when a call comes soon after the last one was answered. */
    private static int streak;
    private static int heard;
    private static long lastAnswer;

    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();

    /** One call of an area thread. */
    private static final class Call {
        final Here here;
        final Area area;
        /** Null if the caller only wants {@link #wanted}. */
        @Nullable
        final Runnable task;
        /** The caller wants to write there himself until his turn is over. */
        @Nullable
        final Area wanted;
        final long since = System.nanoTime();
        @Nullable
        Call next;
        @Nullable
        Throwable thrown;
        volatile boolean done;
        volatile boolean sleeps;
        /** The one that the main thread was at when this one came. */
        @Nullable
        private Call outer;

        Call(final Here here, @Nullable final Runnable task, @Nullable final Area wanted) {
            this.here = here;
            this.area = here.area;
            this.task = task;
            this.wanted = wanted;
        }
    }

    /**
     * An area thread has come to a gate of another area in the middle of a method, so nobody can take the rest of its turn over. It gets that area until its turn is over. The main thread
     * waits for that and does nothing else, but for what this turn calls for.
     */
    public static final class Loan {
        final Area area;
        @Nullable
        volatile Call call;
        volatile boolean over;

        Loan(final Area area) {
            this.area = area;
        }
    }

    private Lane() {
    }

    // ---- area threads

    /**
     * The first line of {@code PaperEventManager.callEvent}, for area threads: by thread, never by the event's async flag. The listeners run on the main thread,
     * which has the area and the turn of the caller meanwhile. Returns when the last one has returned; what they changed, in the event and in the
     * world, is there then. The caller must hold no lock, and nothing it has read before and that a listener can change may be used afterwards, as in Paper.
     *
     * <p>If nobody listens it returns at once.</p>
     *
     * @throws WeftAbort in a parallel loop, which may not call events
     */
    public static void call(final Here here, final Event event) {
        if (here.ofAreaThread && here.area == null) {
            throw WeftAbort.INSTANCE;
        }
        if (event.getHandlers().getRegisteredListeners().length != 0) {
            call(here, () -> Bukkit.getPluginManager().callEvent(event));
        }
    }

    /**
     * The same for anything else that has to happen on the server thread: a kick, a command on a sign, a permission object of a plugin, a write to something of the
     * whole server. On the main thread it just runs. What it throws is thrown here.
     */
    public static void call(final Here here, final Runnable task) {
        if (!here.ofAreaThread) {
            task.run();
            return;
        }
        final Call call = new Call(here, task, null);
        send(call);
        if (call.thrown != null) {
            throw Lane.<RuntimeException>unchecked(call.thrown);
        }
    }

    /** {@link #call(Here, Runnable)} for the calling thread. A thread that ticks nothing runs it itself: what it may do is as in Paper. */
    public static void call(final Runnable task) {
        final Here here = Here.orNull();
        if (here == null) {
            task.run();
        } else {
            call(here, task);
        }
    }

    /** {@link #call(Runnable)} for something that has a result. */
    public static <T> T ask(final Supplier<T> task) {
        final Here here = Here.orNull();
        if (here == null || !here.ofAreaThread) {
            return task.get();
        }
        final Object[] result = new Object[1];
        call(here, () -> result[0] = task.get());
        @SuppressWarnings("unchecked") final T value = (T)result[0];
        return value;
    }

    /** Whether the calling thread has to make a call for things of the whole server. In front of the lambda, so that nothing is made for nothing. */
    public static boolean isCall() {
        return Areas.isAsking() && Here.onAreaThread();
    }

    /** Whether this is an area thread and the entity belongs to another area, so that it has to use {@link #foreign}. In front of the lambda. */
    public static boolean isForeign(@Nullable final Entity entity) {
        return Areas.isAsking() && entity != null && isForeignNow(entity.weft$area);
    }

    /** The same for a place. Land that nobody has is not foreign: the area thread loads or refuses it as it would do otherwise. */
    public static boolean isForeign(final Level level, final double x, final double z) {
        return Areas.isAsking() && level instanceof final ServerLevel server && isForeignNow(server.weft$areas.at(Mth.floor(x) >> 4, Mth.floor(z) >> 4));
    }

    private static boolean isForeignNow(@Nullable final Area area) {
        final Here here = Here.orNull();
        return here != null && here.ofAreaThread && !isOwn(here, area);
    }

    /**
     * A turn wants to write an entity that may belong to another area: the owner of a pet, the thrower of a pearl, whoever gets the statistics of a kill.
     * If it is the caller's own, {@code task} just runs. Else the main thread does it, with both areas at rest. Returns when it is done.
     *
     * <p>Other threads than those of the ticks run it as well: what they may do is as in Paper.</p>
     */
    public static void foreign(final Entity entity, final Runnable task) {
        final Here here = Areas.isAsking() ? Here.orNull() : null;
        if (here == null || isOwn(here, entity.weft$area)) {
            task.run();
        } else {
            call(here, () -> {
                reach(entity);
                task.run();
            });
        }
    }

    /** The same for something that has a result. */
    public static <T> T foreign(final Entity entity, final Supplier<T> task) {
        final Object[] result = new Object[1];
        foreign(entity, () -> {
            result[0] = task.get();
        });
        @SuppressWarnings("unchecked") final T value = (T)result[0];
        return value;
    }

    private static boolean isOwn(final Here here, @Nullable final Area area) {
        return area == null || area == here.area || here.area != null && area.current() == here.area.current();
    }

    /**
     * What a {@link weft.area.Gate} does when it finds that a write would go to another area. The main thread {@link #reach reaches} that area. An area thread stops here until it
     * is at rest, and has it until its turn is over, see {@link Loan}. Holds up the main thread that long, so a place that comes up often should use {@link #foreign}.
     */
    public static void touches(final Here here, final Area area, final Object what) {
        if (here.area != null && here.area.team != null) {
            here.area.team.outside(here, Cause.OTHER, null); // all other areas are at rest: who has the write right is the only one there
        }
        if (!here.ofAreaThread) {
            reach(area);
            return;
        }
        if (isOwn(here, area) || here.area != null && here.area.team != null) {
            return;
        }
        LaneStats.borrowed(here, area, what);
        final Call call = new Call(here, null, area);
        send(call);
        if (call.thrown != null) {
            throw Lane.<RuntimeException>unchecked(call.thrown);
        }
    }

    /** The same for a place. Nothing if nobody has it. */
    public static void touches(final Here here, final Level level, final BlockPos pos, final Object what) {
        if (level instanceof final ServerLevel server) {
            final Area area = server.weft$areas.at(pos);
            if (area != null) {
                touches(here, area, what);
            }
        }
    }

    /** Returns when the main thread has done it, and the area belongs to the caller again. */
    private static void send(final Call call) {
        final Here here = call.here;
        final Area area = call.area;
        if (area == null) {
            throw WeftAbort.INSTANCE;
        }
        if (here.locks != 0) {
            // with the lock held, main could wait for this turn and this turn for main
            throw new IllegalStateException(here + " holds " + here.locks + " locks at a call");
        }
        final Loan loan = here.loan;
        area.atCall();
        if (isOf(loan, area)) {
            loan.call = call;
        } else {
            do {
                call.next = CALLS.get();
            } while (!CALLS.compareAndSet(call.next, call));
        }
        if (mainSleeps) {
            LockSupport.unpark(main);
        }
        boolean relieved = false;
        while (!call.done) {
            if (System.nanoTime() - call.since < SPIN_NANOS) {
                Thread.onSpinWait();
                continue;
            }
            if (!relieved) {
                relieved = true;
                Crew.relieve(1);
            }
            call.sleeps = true;
            if (!call.done) {
                LockSupport.parkNanos(call, 1_000_000L);
            }
            call.sleeps = false;
        }
        if (relieved) {
            Crew.relieve(-1);
        }
        if (isOf(here.loan, area)) {
            area.goOn(); // main waits for the end of this turn, and wants the area at rest only then
        } else {
            area.resume(here);
        }
        final long waited = System.nanoTime() - call.since;
        ++here.calls;
        here.waited += waited;
        LaneStats.waited(waited);
        if (call.wanted == null) {
            follow(here);
        }
    }

    /**
     * A listener can have taken the entity whose turn it is to another area, his own one or that of another call. The rest of the turn writes it, and not every write asks a gate: so
     * the turn borrows that area now.
     */
    private static void follow(final Here here) {
        for (Entity entity; (entity = here.turn.entity) != null && !entity.isRemoved() && !isOwn(here, entity.weft$area) && !Here.holds(entity.weft$area); ) {
            touches(here, entity.weft$area, Cause.TELEPORT);
        }
    }

    private static boolean isOf(@Nullable final Loan loan, final Area area) {
        return loan != null && loan.area == area && !loan.over;
    }

    /**
     * For a command or a function in a turn: it may change anything anywhere. On an area thread the main thread does it, with everything at rest. On the main thread everything rests.
     *
     * @return whether it is done. If not, the caller goes on
     */
    public static boolean everywhere(final Runnable task) {
        if (!Areas.isAsking()) {
            return false;
        }
        final Here here = Here.orNull();
        if (here == null) {
            return false;
        }
        if (!here.ofAreaThread) {
            reachEverything();
            return false;
        }
        call(here, () -> {
            reachEverything();
            task.run();
        });
        return true;
    }

    /**
     * For a teleport: whether this area thread has to let the main thread do it, with {@link #travel}, because the entity or the place is another area's.
     */
    public static boolean isJourney(final Entity entity, final Level level, final double x, final double z) {
        if (!Areas.isAsking()) {
            return false;
        }
        final Here here = Here.orNull();
        return here != null && here.ofAreaThread && (!isOwn(here, entity.weft$area) || here.area == null || !here.area.contains(level, Mth.floor(x) >> 4, Mth.floor(z) >> 4));
    }

    /** The whole teleport, with both ends at rest. */
    public static <T> T travel(final Entity entity, final Level level, final double x, final double z, final Supplier<T> task) {
        return ask(() -> {
            reach(entity);
            reach(level, Mth.floor(x) >> 4, Mth.floor(z) >> 4);
            return task.get();
        });
    }

    // ---- the main thread

    /**
     * When this returns nobody runs in the area, and nobody will until this lane turn is over: the main thread may write everything there.
     * Costs nothing between ticks, at the front, for the caller's own area and for one that rests already. Null is nobody's.
     *
     * <p>The main thread must hold no lock that a turn could want. For a thread that ticks nothing, such as one of a plugin that loads a chunk, nobody rests: what it may do is as in Paper.</p>
     */
    public static void reach(@Nullable final Area wanted) {
        final Here here = wanted != null && Areas.isAsking() ? Here.orNull() : null;
        if (here != null) {
            if (here.area != null && here.area.team != null && wanted.current() != here.area.current()) {
                restTeam(here);
            }
            if (tell(here, wanted)) {
                await(wanted.current());
            }
        }
    }

    /** Tells the area to rest. Whoever wants several tells all of them first, so that they come to rest at the same time. */
    private static boolean tell(final Here here, final Area wanted) {
        if (here.ofAreaThread) {
            throw new IllegalStateException(here + " may not wait for " + wanted);
        }
        final Area area = wanted.current();
        if (here.area != null && here.area.current() == area || area.isWanted()) {
            return false;
        }
        if (here.locks != 0) {
            report("the server thread holds " + here.locks + " locks while it waits for an area");
        }
        area.ask();
        REACHED.add(area);
        return true;
    }

    private static void await(final Area area) {
        if (area.isAtRest()) {
            LaneStats.reached(0L);
            return;
        }
        final long start = System.nanoTime();
        while (!area.isAtRest()) { // nothing it waits for needs the main thread
            if (System.nanoTime() - start < MAIN_SPIN_NANOS) {
                Thread.onSpinWait();
            } else {
                LockSupport.parkNanos(area, 20_000L); // a long turn, or the system has taken its core away
            }
        }
        LaneStats.reached(System.nanoTime() - start);
    }

    private static void reachAll(final Here here, final List<Area> areas) {
        final int from = REACHED.size();
        for (int i = 0; i < areas.size(); ++i) {
            tell(here, areas.get(i));
        }
        for (int i = from; i < REACHED.size(); ++i) {
            await(REACHED.get(i));
        }
    }

    /** The area of an entity, wherever that is when its turn is over. One that is in no level belongs to whoever has it. */
    public static void reach(final Entity entity) {
        if (!Areas.isAsking()) {
            return;
        }
        for (Area area = entity.weft$area; area != null; ) {
            reach(area);
            final Area now = entity.weft$area;
            if (now == area) {
                return;
            }
            area = now; // it went there in the turn that has just ended
        }
    }

    public static void reach(final Level level, final BlockPos pos) {
        reach(level, pos.getX() >> 4, pos.getZ() >> 4);
    }

    /** The area of a chunk. Nothing if there is none: then nobody can be there. */
    public static void reach(final Level level, final int chunkX, final int chunkZ) {
        if (Areas.isAsking() && level instanceof final ServerLevel server) {
            reach(server.weft$areas.at(chunkX, chunkZ));
        }
    }

    /** All areas that have land in this box. */
    public static void reach(final Level level, final AABB box) {
        if (!Areas.isAsking() || !(level instanceof final ServerLevel server)) {
            return;
        }
        final int minX = Mth.floor(box.minX) >> 6;
        final int minZ = Mth.floor(box.minZ) >> 6;
        final int maxX = Mth.floor(box.maxX) >> 6;
        final int maxZ = Mth.floor(box.maxZ) >> 6;
        if (server.weft$areas.isWhole() || (maxX - minX + 1L) * (maxZ - minZ + 1L) > MANY_CELLS) {
            reach(level);
            return;
        }
        for (int z = minZ; z <= maxZ; ++z) {
            for (int x = minX; x <= maxX; ++x) {
                reach(server.weft$areas.at(x << 2, z << 2));
            }
        }
    }

    /** All areas of a level: for lists of all its entities, players or chunks. */
    public static void reach(final Level level) {
        final Here here = Areas.isAsking() ? Here.orNull() : null;
        if (here != null && level instanceof final ServerLevel server) {
            restTeam(here);
            reachAll(here, server.weft$areas.all());
        }
    }

    /** Main thread: if it runs a turn of a team, nobody else does until that is over. */
    private static void restTeam(final Here here) {
        if (here.area != null && here.area.team != null) {
            here.area.team.beforeListeners(here);
        }
    }

    /** Everybody: for a plugin that nobody can follow, and for things of the whole server. */
    public static void reachEverything() {
        final Here here = Areas.isAsking() ? Here.orNull() : null;
        if (here == null) {
            return;
        }
        restTeam(here);
        if (!everything) {
            final int from = REACHED.size();
            for (final ServerLevel level : MinecraftServer.getServer().getAllLevels()) {
                final List<Area> areas = level.weft$areas.all();
                for (int i = 0; i < areas.size(); ++i) {
                    tell(here, areas.get(i));
                }
            }
            for (int i = from; i < REACHED.size(); ++i) {
                await(REACHED.get(i));
            }
            everything = !REACHED.isEmpty();
        }
    }

    /**
     * Does what area threads are waiting for, in the order in which they came. Main thread only, between two turns of its own, and with none of its own areas
     * running: {@link #between} sees to that. If the calls come fast one after the other it waits for the next one a few microseconds.
     *
     * @return whether there was anything
     */
    public static boolean serve() {
        if (CALLS.getPlain() == null && CALLS.get() == null) {
            return false;
        }
        do {
            Call first = null;
            for (Call call = CALLS.getAndSet(null); call != null; ) {
                final Call before = call.next;
                call.next = first;
                first = call;
                call = before;
            }
            for (Call call = first; call != null; ) {
                final Call next = call.next;
                call.next = null;
                streak = call.since - lastAnswer < LINGER_NANOS ? Math.min(streak + 1, 2 * LINGER_AFTER) : Math.max(0, streak - 2);
                run(call);
                lastAnswer = System.nanoTime();
                call = next;
            }
        } while (hasNext());
        return true;
    }

    private static boolean hasNext() {
        if (streak >= LINGER_AFTER) {
            while (CALLS.get() == null && System.nanoTime() - lastAnswer < LINGER_NANOS) {
                Thread.onSpinWait();
            }
        }
        return CALLS.get() != null;
    }

    /**
     * Main has no area left, or should not take one: from now on it only does what the others call for, until {@code done}. Whoever makes that true calls {@link #wakeMain} afterwards.
     */
    public static void serveUntil(final BooleanSupplier done) {
        over();
        main = Thread.currentThread();
        long idle = System.nanoTime();
        while (!done.getAsBoolean()) {
            if (serve() || PluginChannels.send()) {
                idle = System.nanoTime();
            } else if (System.nanoTime() - idle < MAIN_SPIN_NANOS) {
                Thread.onSpinWait();
            } else {
                mainSleeps = true;
                if (CALLS.get() == null && !PluginChannels.isWaiting() && !done.getAsBoolean()) {
                    LockSupport.parkNanos(CALLS, 100_000L);
                }
                mainSleeps = false;
            }
        }
        PluginChannels.sendAll();
    }

    /** What {@link #serveUntil} waits for may be there. Any thread. */
    public static void wakeMain() {
        if (mainSleeps) {
            LockSupport.unpark(main);
        }
    }

    private static void run(final Call call) {
        final Here here = Here.now();
        final Team team = call.area.team;
        if (team != null) {
            team.beforeCall(); // the whole place rests
        }
        final Area area = here.area;
        final Turn turn = here.turn;
        final int before = floor;
        final long outer = Api.beginTurn();
        final long caller = Api.caller(call.here.stamp);
        floor = REACHED.size();
        here.area = call.area;
        here.turn = call.here.turn;
        final boolean startsBehaviours = here.startsBehaviours;
        here.startsBehaviours = call.here.startsBehaviours;
        final boolean outerLane = inLane;
        final boolean outerEverything = everything; // for the call its own area is at rest, and goes on after it
        inLane = true;
        final long start = outerLane ? 0L : System.nanoTime();
        final TurnState state = ((ca.spottedleaf.moonrise.common.util.TickThread)call.here.thread).weft$turnState.lend();
        call.outer = serving;
        serving = call;
        try {
            if (call.wanted != null) {
                reach(call.wanted);
            } else {
                call.task.run();
            }
        } catch (final Throwable thrown) {
            call.thrown = thrown;
        }
        TurnState.takeBack(state);
        call.here.startsBehaviours = here.startsBehaviours;
        here.startsBehaviours = startsBehaviours;
        inLane = outerLane;
        here.turn = turn;
        if (team != null) {
            team.returned(call.here);
        }
        if (call.wanted != null && call.thrown == null) {
            lend(call);
        }
        serving = call.outer;
        here.area = area;
        over();
        if (team != null) {
            team.go();
        }
        everything = outerEverything;
        floor = before;
        Api.endTurn(outer);
        Api.caller(caller);
        if (!call.done) {
            answer(call);
        }
        if (!outerLane) {
            LaneStats.served(System.nanoTime() - start);
        }
    }

    /** Whether what this thread has begun is still going on around the caller: it is the same thread, or the main thread does something that this one waits for. */
    public static boolean isInside(@Nullable final Thread thread) {
        if (thread == null || thread == Thread.currentThread()) {
            return thread != null;
        }
        if (Here.onServerThread()) {
            for (Call call = serving; call != null; call = call.outer) {
                if (call.here.thread == thread) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void answer(final Call call) {
        final Thread thread = call.here.thread; // afterwards the caller may go on
        call.done = true;
        if (call.sleeps) {
            LockSupport.unpark(thread);
        }
    }

    /** The caller goes on, with the area he wants at rest, and main waits until his turn is over. */
    private static void lend(final Call call) {
        final Area area = call.area;
        final Loan loan = new Loan(area);
        call.here.loan = loan;
        area.ask(); // he goes on nevertheless, and notices it between two turns
        final long start = System.nanoTime();
        answer(call);
        for (Area.State state; (state = area.state()) != Area.State.REST; ) {
            final Call next = state == Area.State.CALL ? loan.call : null;
            if (next == null) {
                Thread.onSpinWait();
                continue;
            }
            loan.call = null;
            if (next.wanted != null) {
                reach(next.wanted); // one more, until the same moment
                answer(next);
            } else {
                run(next);
            }
        }
        loan.over = true;
        call.here.loan = null; // he waits for the release, or has left the area and looks at the loan only once at a time
        area.release();
        LaneStats.lent(System.nanoTime() - start);
    }

    /** A lane turn for nobody: code of plugins that the server thread runs beside the areas. What it reaches goes on afterwards. */
    static void own(final Runnable task) {
        final Here here = Here.now();
        final int before = floor;
        final long outer = Api.beginTurn();
        final boolean outerLane = inLane;
        floor = REACHED.size();
        inLane = true;
        try {
            task.run();
        } finally {
            inLane = outerLane;
            over();
            floor = before;
            Api.endTurn(outer);
        }
    }

    /** How many events with listeners the main thread has called while areas run. */
    static int heard() {
        return heard;
    }

    /** The lane turn is over: all areas that were reached go on. Main thread only. Inside of another lane turn those of the other one stay at rest. */
    public static void over() {
        if (REACHED.size() > floor) {
            if (Shared.isShared()) {
                Shared.reached();
            }
            everything = false;
            for (int i = REACHED.size() - 1; i >= floor; --i) {
                REACHED.remove(i).release();
            }
        }
    }

    /**
     * The main thread is about to run listeners. If it is for a turn of its own, what they reach goes on when they are done, not when the turn is over.
     *
     * @return whether {@link #close} has to be called afterwards
     */
    public static boolean open() {
        if (!Areas.isAsking() || Here.onAreaThread()) {
            return false;
        }
        ++heard;
        if (inLane) {
            return false;
        }
        inLane = true;
        floor = REACHED.size(); // what the server code of this turn has reached before stays at rest until the turn is over
        return true;
    }

    public static void close() {
        if (REACHED.size() > floor) {
            over();
            Api.nextTurn(); // mirrors that the listeners have made may belong to somebody who runs now
        }
        floor = 0;
        inLane = false;
        final Here here = Here.now();
        final Entity entity = here.area == null ? null : here.turn.entity;
        if (entity != null && !isOwn(here, entity.weft$area)) {
            reach(entity); // as in follow: until the turn is over
        }
    }

    // ---- both

    /**
     * Between two turns, called by whoever runs an area: an area thread lets the main thread in if it wants the area, the main thread ends its lane turn and does what others
     * wait for. Costs one or two reads if there is nothing to do.
     */
    public static void between(final Here here) {
        if (here.ofAreaThread) {
            here.stamp -= Here.STAMPS;
            here.area.between(here);
            return;
        }
        Api.nextTurn();
        Team.over();
        if (!REACHED.isEmpty()) {
            over();
        }
        if (CALLS.get() != null) {
            serveBetween(here);
        }
    }

    private static void serveBetween(final Here here) {
        final Area area = here.area;
        if (area == null) {
            serve();
            return;
        }
        if (inLane) { // a whole part of a tick that an area thread has called for. The area is his, and he stands
            here.area = null;
            try {
                serve();
            } finally {
                here.area = area;
            }
            return;
        }
        here.leave();
        try {
            serve();
        } finally {
            here.enter(area);
        }
    }

    // ---- checks

    /**
     * Listeners are about to run on the main thread. If an area thread stood here, it would fail with a lock held, so this says it now. Always on for the locks that
     * {@link Locks} counts, with {@link Areas#VERIFY} also for monitors, and for events that nobody listens to.
     */
    public static void beforeListeners(final Event event) {
        final Here here = Here.orNull();
        if (here == null || here.area == null) {
            return;
        }
        if (here.area.team != null && !here.ofAreaThread && event.getHandlers().getRegisteredListeners().length != 0) {
            here.area.team.beforeListeners(here);
        }
        if (here.locks != 0) {
            report(event.getEventName() + " is called with " + here.locks + " locks held");
        }
        if (Areas.VERIFY) {
            final String monitor = Locks.monitorOfServer(event.getClass());
            if (monitor != null) {
                report(event.getEventName() + " is called with a monitor held: " + monitor);
            }
        }
    }

    static void report(final String what) {
        if (REPORTED.add(what)) {
            LOGGER.error("[weft-lane] {}", what, new Throwable());
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> T unchecked(final Throwable thrown) throws T {
        throw (T)thrown;
    }
}
