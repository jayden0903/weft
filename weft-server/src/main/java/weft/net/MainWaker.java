package weft.net;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundClientTickEndPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.MinecraftServer;
import weft.Switch;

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

    private MainWaker() {
    }

    /** Whether the packet changes nothing before the next tick that others could see. */
    public static boolean mayWait(final Packet<?> packet) {
        return packet instanceof ServerboundMovePlayerPacket || packet instanceof ServerboundClientTickEndPacket;
    }

    /** Main thread: a packet has been handled that did not wake it up. */
    public static void handledMove() {
        handledMoves = true;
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
        int next = ASLEEP;
        if (forNextTick && handledMoves && SWITCH.on()) {
            final long nap = Math.min(NAP, nanos - MARGIN);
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
}
