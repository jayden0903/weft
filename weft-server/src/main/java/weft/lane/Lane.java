package weft.lane;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.locks.LockSupport;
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
 * <tr><td>area thread</td><td>{@link #call(Here, Event)}, {@link #call(Here, Runnable)}, {@link #foreign}: the main thread does it, and the call returns when it is done</td></tr>
 * <tr><td>main thread</td><td>{@link #reach(Area) reach}: before it touches anything that is not its own, because of a listener, a task, or the chunk system beside the areas.
 * {@link #serve}: does what area threads are waiting for</td></tr>
 * <tr><td>both</td><td>{@link #between}: between two turns</td></tr>
 * </table>
 *
 * <p><b>Until when a reached area rests.</b> Until the lane turn is over: that of a caller when his call returns, one of the main thread's own turns in
 * {@link #between}, anything else it does in {@link #over}. Nobody has to give an area back.</p>
 *
 * <p><b>Why nothing can lock up.</b> At a call a thread holds no lock ({@link Locks}). Main is the only one that waits for areas, and what it waits
 * for, a turn that runs, ends or comes to a call without main. It runs no turn of its own meanwhile.</p>
 *
 * <p>While the main thread does everything itself, {@code call} and {@code foreign} just do it, and {@code reach} finds everybody at rest.</p>
 */
public final class Lane {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long SPIN_NANOS = 20_000L;
    /** A box over more cells than this reaches the whole level. */
    private static final int MANY_CELLS = 256;

    /** What area threads wait for, in the order in which they came. */
    private static final ConcurrentLinkedQueue<Call> CALLS = new ConcurrentLinkedQueue<>();
    /** The areas that rest for this lane turn. Main thread only. */
    private static final List<Area> REACHED = new ArrayList<>();
    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();

    /** One call of an area thread. */
    private static final class Call {
        final Here here;
        final Area area;
        final Runnable task;
        @Nullable
        Throwable thrown;
        volatile boolean done;

        Call(final Here here, final Runnable task) {
            this.here = here;
            this.area = here.area;
            this.task = task;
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
        if (here.area == null) {
            throw WeftAbort.INSTANCE;
        }
        if (here.locks != 0) {
            // with the lock held, main could wait for this turn and this turn for main
            throw new IllegalStateException(here + " holds " + here.locks + " locks at a call");
        }
        final Call call = new Call(here, task);
        call.area.atCall();
        CALLS.add(call);
        final long start = System.nanoTime();
        while (!call.done) {
            if (System.nanoTime() - start < SPIN_NANOS) {
                Thread.onSpinWait();
            } else {
                LockSupport.parkNanos(call, 1_000_000L);
            }
        }
        call.area.resume(here);
        if (call.thrown != null) {
            throw Lane.<RuntimeException>unchecked(call.thrown);
        }
    }

    /**
     * A turn wants to write an entity that may belong to another area: the owner of a pet, the thrower of a pearl, whoever gets the statistics of a kill.
     * If it is the caller's own, {@code task} just runs. Else the main thread does it, with both areas at rest. Returns when it is done.
     *
     * <p>Other threads than those of the ticks run it as well: what they may do is as in Paper.</p>
     */
    public static void foreign(final Entity entity, final Runnable task) {
        final Here here = Areas.isRunning() ? Here.orNull() : null;
        if (here == null || isOwn(here, entity.weft$area)) {
            task.run();
        } else {
            call(here, () -> {
                reach(entity);
                task.run();
            });
        }
    }

    private static boolean isOwn(final Here here, @Nullable final Area area) {
        return area == null || area == here.area || here.area != null && area.current() == here.area.current();
    }

    /**
     * What a {@link weft.area.Gate} does when it finds that a write would go to another area. The main thread {@link #reach reaches} that area. An area thread
     * can not go on: the gate is too late to give the rest of the method away.
     *
     * @throws IllegalStateException on an area thread. The place that wrote has to use {@link #foreign}
     */
    public static void touches(final Here here, final Area area, final Object what) {
        if (here.ofAreaThread) {
            throw new IllegalStateException(here + " in " + here.area + " touches " + what + " of " + area + " without Lane.foreign");
        }
        reach(area);
    }

    // ---- the main thread

    /**
     * When this returns nobody runs in the area, and nobody will until this lane turn is over: the main thread may write everything there.
     * Costs nothing between ticks, at the front, for the caller's own area and for one that rests already. Null is nobody's.
     *
     * <p>Main thread only. It must hold no lock that a turn could want.</p>
     */
    public static void reach(@Nullable final Area wanted) {
        if (wanted == null || !Areas.isRunning()) {
            return;
        }
        final Here here = Here.now();
        if (here.ofAreaThread) {
            throw new IllegalStateException(here + " may not wait for " + wanted);
        }
        final Area area = wanted.current();
        if (here.area != null && here.area.current() == area || area.isWanted()) {
            return;
        }
        if (here.locks != 0) {
            report("the server thread holds " + here.locks + " locks while it waits for an area");
        }
        area.want();
        REACHED.add(area);
    }

    /** The area of an entity, wherever that is when its turn is over. One that is in no level belongs to whoever has it. */
    public static void reach(final Entity entity) {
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
        if (Areas.isRunning() && level instanceof final ServerLevel server) {
            reach(server.weft$areas.at(chunkX, chunkZ));
        }
    }

    /** All areas that have land in this box. */
    public static void reach(final Level level, final AABB box) {
        if (!Areas.isRunning() || !(level instanceof final ServerLevel server)) {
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
        if (Areas.isRunning() && level instanceof final ServerLevel server) {
            for (final Area area : server.weft$areas.all()) {
                reach(area);
            }
        }
    }

    /** Everybody: for a plugin that nobody can follow, and for things of the whole server. */
    public static void reachEverything() {
        if (Areas.isRunning()) {
            for (final ServerLevel level : MinecraftServer.getServer().getAllLevels()) {
                reach(level);
            }
        }
    }

    /**
     * Does what area threads are waiting for, in the order in which they came. Main thread only, between two turns of its own, and with none of its own areas
     * running: {@link #between} sees to that.
     *
     * @return whether there was anything
     */
    public static boolean serve() {
        boolean any = false;
        for (Call call; (call = CALLS.poll()) != null; any = true) {
            run(call);
        }
        return any;
    }

    private static void run(final Call call) {
        final Here main = Here.now();
        final Area area = main.area;
        final Turn turn = main.turn;
        if (call.area.team != null) {
            call.area.team.beforeCall(); // the whole place rests
        }
        final TurnState state = Shared.isShared() ? call.here.thread.weft$turnState.lend() : null;
        main.area = call.area;
        main.turn = call.here.turn;
        try {
            call.task.run();
        } catch (final Throwable thrown) {
            call.thrown = thrown;
        } finally {
            main.area = area;
            main.turn = turn;
            if (state != null) {
                TurnState.takeBack(state);
            }
            if (call.area.team != null) {
                call.area.team.returned(call.here);
            }
            over();
            call.done = true;
            LockSupport.unpark(call.here.thread);
        }
    }

    /** The lane turn is over: all areas that were reached go on. Main thread only. */
    public static void over() {
        Team.over();
        if (!REACHED.isEmpty()) {
            for (final Area area : REACHED) {
                area.release();
            }
            REACHED.clear();
        }
    }

    // ---- both

    /**
     * Between two turns, called by whoever runs an area: an area thread lets the main thread in if it wants the area, the main thread ends its lane turn and does what others
     * wait for. Costs one or two reads if there is nothing to do.
     */
    public static void between(final Here here) {
        final Area area = here.area;
        if (here.ofAreaThread) {
            area.between(here);
            return;
        }
        over();
        if (!CALLS.isEmpty()) {
            here.leave();
            try {
                serve();
            } finally {
                here.enter(area);
            }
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
