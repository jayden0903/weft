package weft.net;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.Util;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundClientTickEndPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.MinecraftServer;
import weft.Switch;
import weft.world.Warmup;

/**
 * How other threads wake up the main thread while it waits for the next tick. In Paper every packet does, and with many
 * players it is woken up for each of them, which costs both threads more than handling the packet.
 *
 * <p>Here it is woken up once and not while it is awake anyway. After it has handled moves of players it takes a nap of a
 * few milliseconds, during which further moves wait. All other packets and tasks wake it as before.</p>
 */
public final class MainWaker {

    public static final Switch SWITCH = Switch.of("lazywake", true);

    /** How long a move may wait. If players have been quiet for this long, the next move is handled at once. */
    private static final long NAP = Long.getLong("weft.net.napMicros", 5000) * 1000L;
    /** Before the next tick, so that no move misses it. */
    private static final long MARGIN = 1_000_000L;
    private static final long SHORTEST = 200_000L;

    /**
     * {@code weft.awake}: for so many milliseconds of each tick the main thread does not sleep. What the tick itself does not need of them, it waits without
     * sleeping before the next one starts, or uses it for {@link Warmup}. Off by default, because it costs that part of one processor; 25 is a good
     * number. Many hosts lower the clock of a virtual machine that works little: there a tick of 11 ms can take 19. Under load the clock rises by itself, and
     * nothing is added. While nobody is online it sleeps as without the option.
     */
    private static final long BUSY = Math.clamp(Long.getLong("weft.awake", 0L), 0L, 50L) * 1_000_000L;

    /** So often it looks for the tasks that do not wake it, those of the chunk system. */
    private static final long GLANCE = 100_000L;

    private static final int AWAKE = 0;
    private static final int NAPPING = 1; // for a short time, whatever may wait must not wake it
    private static final int ASLEEP = 2;

    private static final VarHandle STATE;

    static {
        try {
            STATE = MethodHandles.lookup().findStaticVarHandle(MainWaker.class, "state", int.class);
        } catch (final ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @SuppressWarnings("FieldMayBeFinal")
    private static volatile int state = AWAKE;
    private static boolean handledMoves; // main thread: since the last nap
    private static long watch; // main thread: how long before the next tick it stops sleeping

    private MainWaker() {
    }

    /** Main thread: the tick that began at this time is over. */
    public static void tickEnded(final MinecraftServer server, final long began) {
        if (BUSY != 0L) {
            final long now = Util.getNanos();
            watch = server.getPlayerCount() == 0 ? 0L : Math.max(0L, BUSY - (now - began));
            Warmup.tickEnded(now, server.weft$nextTickTime(), watch);
        }
    }

    /** Whether the packet changes nothing before the next tick that others could see. */
    public static boolean mayWait(final Packet<?> packet) {
        return packet instanceof ServerboundMovePlayerPacket || packet instanceof ServerboundClientTickEndPacket;
    }

    /** A packet has been handled that did not wake the main thread up. By that thread, or by one that runs an area. */
    public static void handledMove() {
        if (!handledMoves) {
            handledMoves = true;
        }
    }

    /** After a task was added to a queue of the main thread. */
    public static void wake(final Thread main, final boolean mayWait) {
        if (!SWITCH.on()) {
            LockSupport.unpark(main);
            return;
        }
        // The main thread looks at the queue once more after it has changed the state. So it either finds the task or this sees the new state.
        final int state = MainWaker.state;
        if (state == ASLEEP || state == NAPPING && !mayWait) {
            if (STATE.compareAndSet(state, AWAKE)) {
                LockSupport.unpark(main);
            }
        }
    }

    /**
     * Main thread, instead of {@code LockSupport.parkNanos}, if there was nothing to do.
     *
     * @param forNextTick whether the time ends with the next tick
     */
    public static void park(final MinecraftServer server, final long nanos, final boolean forNextTick) {
        long time = nanos;
        if (BUSY != 0L && forNextTick) {
            final long lead = Warmup.lead();
            final long left = server.weft$nextTickTime() - Util.getNanos();
            if (lead != 0L && left <= lead) {
                Warmup.step(server);
                return;
            }
            if (left <= watch) {
                watch(server, Math.min(nanos, left - lead));
                return;
            }
            time = Math.min(nanos, left - Math.max(lead, watch));
        }
        int next = ASLEEP;
        if (forNextTick && handledMoves && SWITCH.on()) {
            final long nap = Math.min(Math.min(NAP, nanos - MARGIN), time);
            if (nap >= SHORTEST) {
                next = NAPPING;
                time = nap;
            }
        }
        handledMoves = false;
        state = next;
        if (!server.weft$hasPendingTasks()) {
            LockSupport.parkNanos("waiting for tasks", time);
        }
        state = AWAKE;
    }

    /** Until something comes, or for at most that long. The state stays {@link #AWAKE}, so nobody has to wake this thread. */
    private static void watch(final MinecraftServer server, final long nanos) {
        final long until = System.nanoTime() + Math.min(nanos, GLANCE);
        while (!server.weft$hasPendingTasks() && System.nanoTime() < until) {
            Thread.onSpinWait();
        }
    }
}
