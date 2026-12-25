package weft.area;

import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.HashCommon;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import javax.annotation.Nullable;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundChunkBatchReceivedPacket;
import net.minecraft.network.protocol.game.ServerboundClientTickEndPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.network.protocol.game.ServerboundSwingPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.thread.BlockableEventLoop;
import org.slf4j.Logger;
import weft.Switch;
import weft.Timings;
import weft.lane.HandOver;
import weft.lane.Lane;
import weft.lane.PluginBlocks;
import weft.lane.PluginTurns;
import weft.net.Tape;
import weft.state.Shared;
import weft.state.TurnState;

/**
 * Packets of players, by the areas in which they are. Paper's server thread handles one after the other, whatever other threads have put into its queue. When a tick is over, all that have come meanwhile
 * wait there, and on a server without time between its ticks these are all packets that there are.
 *
 * <p>So the server thread takes what stands at the head of the queue as long as these are packets, gives each to the area of the player if it only reaches around him ({@link #isLocal}), and all threads
 * handle them. The others have their turn afterwards, on the server thread, together with all that their players have sent behind them. The first task that is no packet ends the round. So every
 * other task runs after all that were before it in the queue and before all that were behind it, and the packets of a player keep their order. Those of different players come over different
 * connections, so nobody can say which was the first.</p>
 *
 * <p>Most of those that come during the tick never get there: whoever has run an area handles what has come for its players until then, and a thread that finds no area to run goes through those
 * that are done until all are ({@link #drain}). That is the time in which it would wait. What it has handled is passed over when its turn comes in the queue of the server thread, so other tasks
 * that the server thread has got during the tick come after it and not between.</p>
 *
 * <p>Few packets are not worth a round, and when plugins hear most of them ({@code PlayerMoveEvent}) the server thread does better alone. Both is measured.</p>
 */
public final class PacketRound {

    public static final Switch SWITCH = Switch.of("areas.packets", true);
    /** Also what players do with blocks, items and entities. */
    private static final Switch DEEDS = Switch.of("areas.packets.deeds", true);
    /** Off: all packets wait for the end of the tick. */
    private static final Switch EARLY = Switch.of("areas.packets.early", true);

    private static final Logger LOGGER = LogUtils.getLogger();
    /** For measurements: all packets between two ticks wait for each other, as on a server that has no time there. */
    private static final boolean FULL = Boolean.getBoolean("weft.areas.packets.full");
    /** What a round costs before it saves anything, in nanoseconds. */
    private static final long ROUND_NANOS = Long.getLong("weft.areas.packets.roundMicros", 40L) * 1_000L;
    /** What a listener costs the server thread, as for {@link weft.lane.Phase}. */
    private static final long CALL_NANOS = Long.getLong("weft.lane.callNanos", 2_500L);
    /** So often without rounds, then it is tried again. */
    private static final int PAUSE = 63;

    /** A packet in the queue of the server thread, and in that of its player. */
    public static final class Queued implements Runnable {

        final ServerGamePacketListenerImpl listener;
        final boolean local;
        /** Null when it has been handled. By the server thread, or while areas run by whoever has the area of the player. */
        @Nullable
        private Runnable handler;

        Queued(final ServerGamePacketListenerImpl listener, final boolean local, final Runnable handler) {
            this.listener = listener;
            this.local = local;
            this.handler = handler;
        }

        @Override
        public void run() {
            final Runnable handler = this.handler;
            if (handler != null) {
                this.handler = null;
                this.listener.weft$packets.remove(this); // the first one
                handler.run();
            }
        }
    }

    /** So many ticks are counted together, with {@code -Dweft.areas.packets.count}: which packets the server thread handles, how long that takes, and which of them plugins hear. */
    private static final int COUNTED_TICKS = Integer.getInteger("weft.areas.packets.count", 0);
    public static final boolean COUNTS = COUNTED_TICKS > 0;

    /** A packet when it is counted. */
    private static final class Counted implements Runnable {

        private static final Map<Class<?>, long[]> SUMS = new HashMap<>();
        private static int listeners;
        private static int from = -1;
        private static boolean inside;

        private final Class<?> type;
        private final boolean local;
        private final Runnable handler;

        Counted(final Class<?> type, final boolean local, final Runnable handler) {
            this.type = type;
            this.local = local;
            this.handler = handler;
        }

        @Override
        public void run() {
            if (!Here.onServerThread() || inside) {
                this.handler.run();
                return;
            }
            final int before = listeners;
            final long start = System.nanoTime();
            inside = true;
            try {
                this.handler.run();
            } finally {
                inside = false;
                final long[] sums = SUMS.computeIfAbsent(this.type, type -> new long[5]);
                final int at = listeners == before ? 0 : 2;
                ++sums[at];
                sums[at + 1] += System.nanoTime() - start;
                sums[4] = this.local ? 1L : 0L;
            }
            if (from == -1) {
                from = MinecraftServer.currentTick;
            } else if (MinecraftServer.currentTick - from >= COUNTED_TICKS) {
                write(MinecraftServer.currentTick - from);
            }
        }

        private static void write(final int ticks) {
            from = MinecraftServer.currentTick;
            final long[] all = new long[2];
            final long[] free = new long[2]; // around the player, and nobody hears them
            final StringBuilder types = new StringBuilder();
            SUMS.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue()[1] + b.getValue()[3], a.getValue()[1] + a.getValue()[3])).forEach(entry -> {
                final long[] sums = entry.getValue();
                all[0] += sums[0] + sums[2];
                all[1] += sums[1] + sums[3];
                if (sums[4] != 0L) {
                    free[0] += sums[0];
                    free[1] += sums[1];
                }
                types.append(String.format(java.util.Locale.ROOT, "; %s%s unheard %.2f x %.1f us, heard %.2f x %.1f us", entry.getKey().getSimpleName(), sums[4] != 0L ? "" : " (reaches farther)",
                    (double)sums[0] / ticks, sums[1] / 1e3 / Math.max(1L, sums[0]), (double)sums[2] / ticks, sums[3] / 1e3 / Math.max(1L, sums[2])));
            });
            LOGGER.info("[weft-packets] {} ticks, per tick {} packets with {} us, of them unheard and around their player {} with {} us{}", ticks, all[0] / ticks, all[1] / 1000L / ticks,
                free[0] / ticks, free[1] / 1000L / ticks, types);
            SUMS.clear();
        }
    }

    /** A listener of a plugin is called. Only while packets are counted. */
    public static void heard() {
        if (Here.onServerThread()) {
            ++Counted.listeners;
        }
    }

    // Main thread only
    private static final List<TickTask> TASKS = new ArrayList<>();
    /** Those of them that are for the server thread. */
    private static final List<TickTask> REST = new ArrayList<>();
    private static final List<Area> AREAS = new ArrayList<>();
    private static final List<ServerLevel> LEVELS = new ArrayList<>();
    /** Nanoseconds for a packet, as an average over the last ones. */
    private static long each = 4_000L;
    private static int pause;
    /** What the last ends of a tick had to do, in nanoseconds for one thread. */
    private static long atEnd;
    private static int rounds;
    private static long handled;
    /** What {@link #drain} took, and how long it stood still meanwhile because the server thread had to call listeners. */
    private static final LongAdder DRAINED = new LongAdder();
    private static final LongAdder STOOD = new LongAdder();

    private PacketRound() {
    }

    /** For {@code PacketUtils}, by the thread that has got the packet: what goes into the queue for it. */
    public static Runnable task(final Packet<?> packet, final Object listener, final Runnable wanted) {
        final Runnable handler = COUNTS && listener instanceof ServerGamePacketListenerImpl ? new Counted(packet.getClass(), isLocal(packet), wanted) : wanted;
        if (!Areas.ENABLED || !(listener instanceof final ServerGamePacketListenerImpl game)) {
            return handler;
        }
        final Queued queued = new Queued(game, isLocal(packet) && !PluginTurns.isOfPlugin(game.connection, game), handler);
        game.weft$packets.add(queued);
        return queued;
    }

    /** The same for a command, which gets into the queue without {@code PacketUtils}: what the player sends after it must not be handled before it. */
    public static Runnable command(final ServerGamePacketListenerImpl listener, final Runnable handler) {
        if (!Areas.ENABLED || MinecraftServer.getServer().isSameThread()) {
            return handler; // it is run at once
        }
        final Queued queued = new Queued(listener, false, handler);
        listener.weft$packets.add(queued);
        return queued;
    }

    /** Whether its handler only reads and writes the player and what is around him. Blocks and items of a plugin's classes have code of that plugin for what he does with them. */
    private static boolean isLocal(final Packet<?> packet) {
        return packet instanceof ServerboundMovePlayerPacket || packet instanceof ServerboundClientTickEndPacket || packet instanceof ServerboundPlayerInputPacket
            || packet instanceof ServerboundSwingPacket || packet instanceof ServerboundSetCarriedItemPacket || packet instanceof ServerboundChunkBatchReceivedPacket
            || DEEDS.on() && !PluginBlocks.any && (packet instanceof ServerboundPlayerActionPacket || packet instanceof ServerboundUseItemOnPacket || packet instanceof ServerboundUseItemPacket
            || packet instanceof ServerboundInteractPacket || packet instanceof ServerboundPlayerCommandPacket);
    }

    /** Main thread, when the areas are done: whether so many packets will probably wait at the end of the tick that all threads are needed again. */
    static boolean isLikely() {
        return atEnd > ROUND_NANOS && pause == 0 && SWITCH.on();
    }

    /** At the end of a tick. */
    public static void endTick(final MinecraftServer server) {
        final long before = handled;
        runAllTasks(server);
        atEnd += ((handled - before) * each - atEnd) / 4L;
        Crew.release();
    }

    /** Between two ticks. */
    public static void betweenTicks(final MinecraftServer server) {
        if (FULL) {
            for (long left; (left = server.weft$nextTickTime() - 4_000_000L - System.nanoTime()) > 0L; ) {
                LockSupport.parkNanos(server, left);
            }
        }
        runAllTasks(server);
    }

    /** Instead of {@code runAllTasks} between two ticks and at the end of one. Main thread. */
    public static void runAllTasks(final MinecraftServer server) {
        final boolean rounds = SWITCH.on() && Areas.divides() && Crew.parallelism() > 1 && !Crew.isBusy() && !Areas.isRunning();
        final long drained = DRAINED.sumThenReset();
        if (STOOD.sumThenReset() > drained) {
            pause = PAUSE;
            Trace.task("no more packets while areas run, listeners", System.nanoTime());
        }
        if (drained != 0L) {
            Trace.task("packets while areas ran", System.nanoTime() - drained);
        }
        if (!rounds || pause > 0) {
            pause -= rounds ? 1 : 0;
            while (server.pollTask()) {
            }
            return;
        }
        do {
            round(server);
        } while (server.pollTask());
    }

    private static void round(final MinecraftServer server) {
        ++rounds;
        for (TickTask task; (task = server.weft$nextTask()) != null && task.weft$task() instanceof final Queued packet; ) {
            server.weft$takeTask();
            if (packet.handler == null) {
                continue;
            }
            TASKS.add(task);
            final ServerGamePacketListenerImpl listener = packet.listener;
            final Area area = packet.local && listener.weft$waits != rounds ? areaOf(listener.player) : null;
            if (area == null) {
                listener.weft$waits = rounds; // and all that he has sent after it
                REST.add(task);
                continue;
            }
            if (area.packets.isEmpty()) {
                AREAS.add(area);
            }
            area.packets.add(task);
        }
        if (TASKS.isEmpty()) {
            return;
        }
        handled += TASKS.size();
        final long start = System.nanoTime();
        try {
            if (AREAS.size() < 2 || (TASKS.size() - REST.size()) * each < ROUND_NANOS) {
                for (final Area area : AREAS) {
                    area.packets.clear();
                }
                alone(server, TASKS);
                learn(System.nanoTime() - start, TASKS.size());
            } else {
                together(start);
                for (final Area area : AREAS) {
                    alone(server, area.leftPackets); // of players who went elsewhere, before what they have sent behind it
                }
                alone(server, REST);
            }
        } finally {
            for (final Area area : AREAS) {
                area.leftPackets.clear();
            }
            TASKS.clear();
            REST.clear();
            AREAS.clear();
            LEVELS.clear();
        }
    }

    private static void alone(final MinecraftServer server, final List<TickTask> tasks) {
        for (int i = 0; i < tasks.size(); ++i) {
            server.doRunTask(tasks.get(i));
            server.moonrise$executeMidTickTasks(); // as after each task that is polled
        }
    }

    /** Null if no other thread may run what he does. */
    @Nullable
    private static Area areaOf(final ServerPlayer player) {
        if (player.isRemoved() || player.weft$area == null) {
            return null;
        }
        final Area area = player.weft$area.current();
        return area.ownsLists() && area.level.weft$areas.isDivided() && area != area.level.weft$areas.nowhere() ? area : null;
    }

    private static void learn(final long nanos, final int packets) {
        each += (Math.min(nanos / packets, 100_000L) - each) / 8L;
    }

    private static void together(final long start) {
        AREAS.sort((a, b) -> Integer.compare(b.packets.size(), a.packets.size()));
        for (final Area area : AREAS) {
            if (!LEVELS.contains(area.level)) {
                LEVELS.add(area.level);
            }
        }
        final int heard = Lane.heardInAll();
        final Round work = new Round(AREAS.toArray(new Area[0]));
        Areas.begin(true, true);
        Shared.begin(LEVELS);
        Tape.handOver();
        AreaRun.beginBeside();
        try {
            work.run();
        } finally {
            AreaRun.endBeside();
            Shared.end();
            Areas.end();
            Tape.endRound();
        }
        for (final Area area : AREAS) {
            area.level.weft$subTicks(area.subTicks);
        }
        Timings.packetRound(start);
        Trace.task("a round of packets", start);
        final long spent = work.nanos.sum();
        learn(spent, TASKS.size() - REST.size());
        if ((Lane.heardInAll() - heard) * CALL_NANOS > spent) {
            pause = PAUSE;
            Trace.task("no more rounds of packets, listeners", start);
        }
        work.rethrow();
    }

    private static final class Round extends Work {

        private final Area[] areas;
        private final AtomicInteger next = new AtomicInteger();
        private final AtomicInteger done = new AtomicInteger();
        private final LongAdder nanos = new LongAdder();
        @Nullable
        private volatile Throwable thrown;

        Round(final Area[] areas) {
            this.areas = areas;
        }

        void run() {
            Crew.publish(this, this.areas.length - 1);
            do { // whatever happens here, nobody may go on while an area runs, and none is left out: perhaps no other thread is awake
                try {
                    this.work();
                    Lane.serveUntil(() -> this.done.get() == this.areas.length);
                } catch (final Throwable thrown) {
                    this.thrown = thrown;
                }
            } while (this.done.get() != this.areas.length);
            Crew.withdraw();
        }

        @Override
        protected void work() {
            final Here here = Here.now();
            while (this.next.get() < this.areas.length && (!here.ofAreaThread || Crew.mayGoOn((AreaThread)here.thread))) {
                if (!here.ofAreaThread) {
                    Lane.serve();
                }
                final int index = this.next.getAndIncrement();
                if (index >= this.areas.length) {
                    return;
                }
                final long start = System.nanoTime();
                final long waited = here.waited;
                try {
                    handle(here, this.areas[index]);
                } catch (final Throwable thrown) {
                    LOGGER.error("Handling packets in {}", this.areas[index], thrown);
                    this.thrown = thrown;
                } finally {
                    this.nanos.add(System.nanoTime() - start - (here.waited - waited));
                    if (this.done.incrementAndGet() == this.areas.length) {
                        Lane.wakeMain();
                    }
                }
            }
        }

        void rethrow() {
            if (this.thrown != null && OneThread.takes(this.thrown)) {
                return;
            }
            if (this.thrown instanceof final Error error) {
                throw error;
            }
            if (this.thrown instanceof final RuntimeException exception) {
                throw exception;
            }
        }
    }

    /** The packets of an area, in the order in which they came. Whoever calls this runs it meanwhile. */
    private static void handle(final Here here, final Area area) {
        here.enter(area);
        final TurnState state = TurnState.now();
        state.area = area.areaState();
        area.subTicks = Math.max(area.subTicks, area.level.weft$subTicks());
        HandOver.begin(here);
        int i = 0;
        try {
            boolean due = false; // once it is, it stays so: a packet must not overtake one that its player has sent before
            for (; i < area.packets.size(); ++i) {
                due = due || HandOver.isDue(here);
                if (due || !handle(here, area, (Queued)area.packets.get(i).weft$task())) {
                    area.leftPackets.add(area.packets.get(i));
                }
            }
        } finally {
            while (++i < area.packets.size()) { // after an error those behind it are still there, and nobody else has them
                area.leftPackets.add(area.packets.get(i));
            }
            area.packets.clear();
            state.area = null;
            here.leave();
            if (!here.ofAreaThread) {
                Lane.over();
            }
            area.level.weft$areas.slate.write(area);
        }
    }

    /** @return false if a listener has taken the player to another area meanwhile, where somebody else may write him now. Then nothing was done */
    private static boolean handle(final Here here, final Area area, final Queued packet) {
        Lane.between(here);
        if (!Here.runs(packet.listener.player)) {
            return false;
        }
        here.turn.begin(packet.listener.player, HashCommon.murmurHash3(area.entitySeed() + ++area.packetsHandled * 0x9E3779B97F4A7C15L));
        try {
            packet.run();
        } catch (final Exception exception) { // as in BlockableEventLoop.doRunTask
            LOGGER.error("Error executing task on {}", area, exception);
            if (BlockableEventLoop.isNonRecoverable(exception)) {
                throw exception;
            }
        } finally {
            here.turn.end();
        }
        return true;
    }

    // ---- while the areas run

    /** Main thread, before they run: whether whoever is done with an area looks for packets. */
    static boolean isEarly() {
        return EARLY.on() && SWITCH.on() && pause == 0;
    }

    /** Whether something has come for the players of an area that is done. By any thread. */
    static boolean isWaiting(final Area area) {
        final List<ServerPlayer> players = area.players;
        for (int i = 0; i < players.size(); ++i) {
            final ServerGamePacketListenerImpl listener = players.get(i).connection;
            if (listener != null && listener.weft$packets.peek() instanceof final Queued packet && packet.local) {
                return true;
            }
        }
        return false;
    }

    /**
     * What has come for the players of the area until now, by the thread that runs it, in the order in which each of them has sent it. One that needs the server thread stays where it is, and all behind it.
     *
     * @param goesOn whether there is still time, or null
     */
    static void drain(final Here here, final Area area, @Nullable final BooleanSupplier goesOn) {
        final List<ServerPlayer> players = area.players;
        long start = 0L;
        long waited = 0L;
        for (int i = 0; i < players.size(); ++i) {
            final ServerPlayer player = players.get(i);
            final ServerGamePacketListenerImpl listener = player.connection;
            while (listener != null && listener.weft$packets.peek() instanceof final Queued packet && packet.local && listener.player == player && areaOf(player) == area
                && (goesOn == null || goesOn.getAsBoolean())) {
                if (start == 0L) {
                    start = System.nanoTime();
                    waited = here.waited;
                }
                if (HandOver.isDue(here)) {
                    i = players.size(); // the rest waits for the end of the tick
                    break;
                }
                if (!handle(here, area, packet)) {
                    break; // it stays where it is
                }
            }
        }
        if (start != 0L) {
            final long stood = here.waited - waited;
            STOOD.add(stood);
            DRAINED.add(System.nanoTime() - start - stood);
        }
    }
}
