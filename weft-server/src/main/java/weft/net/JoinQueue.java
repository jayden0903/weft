package weft.net;

import java.util.ArrayDeque;
import net.minecraft.ReportedException;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.network.protocol.configuration.ServerboundFinishConfigurationPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import weft.Switch;

/**
 * Spreads joins over ticks by the time they take. Paper only limits their number, and only for the login step, so many
 * clients that finish the configuration phase together are all placed into the world within one tick.
 *
 * <p>For a player who has to wait, everything happens as if the last packet of the configuration phase had arrived a
 * little later. A join that fits into the budget, so also the first one of nearly every tick, is not delayed at all.</p>
 *
 * <p>Main thread only.</p>
 */
public final class JoinQueue {

    public static final Switch SWITCH = Switch.of("join.queue", true);

    /** Time for joins in a tick that has no time left. A tick with idle time uses all of it. */
    private static final long BUDGET = Long.getLong("weft.join.budgetMs", 10L) * 1_000_000L;
    /**
     * A tick does at least one login step and places at least one player, whatever the budget says, so that neither waits for
     * the other. But not both if they usually take longer than this together, as they do when the server has just started: then
     * they take turns.
     */
    private static final long BUDGET_FOR_BOTH = 3L * BUDGET;
    /** Part of the idle time that is left for other tasks. */
    private static final long SPARE = 2_000_000L;
    /**
     * Nobody waits longer than this for the budget, so a server without idle time lets players in as fast as Paper, only this
     * much later. The connection of a waiting player is silent, and both of its ends give up after 30 seconds of that.
     */
    private static final long LONGEST_WAIT = 2_000_000_000L;

    private static final ArrayDeque<Waiting> WAITING = new ArrayDeque<>();
    private static final Step LOGIN = new Step(10_000_000L);
    private static final Step PLACE = new Step(40_000_000L);
    /** What was done last. */
    private static Step last;
    private static int tick;
    private static long spent;
    private static boolean placing;

    private record Waiting(ServerConfigurationPacketListenerImpl listener, ServerboundFinishConfigurationPacket packet, long since) {
    }

    /** One kind of work, with the time that it usually takes. */
    private static final class Step {
        private int count;
        private long average;

        /** @param first how long it takes the first time: loading classes, and nothing is compiled */
        private Step(final long first) {
            this.average = first;
        }

        private boolean isFirst() {
            return this.count == 0 && (spent == 0L || spent + this.average <= BUDGET_FOR_BOTH);
        }

        private void done(final long start) {
            final long took = System.nanoTime() - start;
            ++this.count;
            this.average += (took - this.average) / 2L;
            spent += took;
            last = this;
        }
    }

    private JoinQueue() {
    }

    private static void startTick() {
        if (tick != MinecraftServer.currentTick) {
            tick = MinecraftServer.currentTick;
            spent = 0L;
            LOGIN.count = 0;
            PLACE.count = 0;
        }
    }

    private static boolean waitedLong(final long since) {
        return System.nanoTime() - since >= LONGEST_WAIT;
    }

    /**
     * Whether one more player may do the login step in this tick, in addition to Paper's limit of their number.
     *
     * @param since when the player became ready for it, from {@link System#nanoTime}
     */
    public static boolean mayLogin(final long since) {
        startTick();
        if (SWITCH.on() && last == LOGIN && !WAITING.isEmpty() && LOGIN.average + PLACE.average > BUDGET_FOR_BOTH && !waitedLong(since)) {
            return false; // it is the turn of the others
        }
        return !SWITCH.on() || LOGIN.isFirst() || spent + LOGIN.average <= BUDGET || waitedLong(since);
    }

    public static void loginDone(final long start) {
        startTick();
        LOGIN.done(start);
    }

    private static boolean mayPlace(final MinecraftServer server) {
        startTick();
        return !SWITCH.on() || PLACE.isFirst() || spent + PLACE.average <= BUDGET
            || server.weft$nextTickTime() - System.nanoTime() - SPARE >= PLACE.average;
    }

    /** Places the player now or, if the tick has no time for it, puts the player at the end of the queue. */
    public static void placeOrWait(final MinecraftServer server, final ServerConfigurationPacketListenerImpl listener, final ServerboundFinishConfigurationPacket packet) {
        if (placing || !WAITING.isEmpty() || !mayPlace(server)) {
            listener.weft$waitingToJoin = true;
            WAITING.add(new Waiting(listener, packet, System.nanoTime()));
            return;
        }
        place(listener);
    }

    private static void place(final ServerConfigurationPacketListenerImpl listener) {
        final long start = System.nanoTime();
        placing = true;
        try {
            listener.weft$place();
        } finally {
            placing = false;
            PLACE.done(start);
        }
    }

    /** Called when the tick is done and the server would wait for the next one. */
    public static void drain(final MinecraftServer server) {
        if (placing) {
            return;
        }
        while (!WAITING.isEmpty() && (mayPlace(server) || waitedLong(WAITING.peek().since))) {
            final Waiting next = WAITING.poll();
            next.listener.weft$waitingToJoin = false;
            handle(next.listener, next.packet);
        }
    }

    /** What {@link PacketUtils#ensureRunningOnSameThread} does around the handler of a packet. */
    private static void handle(final ServerConfigurationPacketListenerImpl listener, final ServerboundFinishConfigurationPacket packet) {
        PacketUtils.packetProcessing.push(listener);
        try {
            if (listener.processedDisconnect || !listener.shouldHandleMessage(packet)) {
                return;
            }
            place(listener);
        } catch (final Exception exception) {
            if (exception instanceof ReportedException reported && reported.getCause() instanceof OutOfMemoryError) {
                throw PacketUtils.makeReportedException(exception, packet, listener);
            }
            listener.onPacketError(packet, exception);
        } finally {
            PacketUtils.packetProcessing.pop();
        }
    }
}
