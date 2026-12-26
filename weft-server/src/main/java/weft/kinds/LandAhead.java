package weft.kinds;

import com.mojang.logging.LogUtils;
import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import javax.annotation.Nullable;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import weft.Switch;
import weft.Timings;
import weft.Verify;
import weft.Weft;
import weft.area.Here;
import weft.world.LandPace;

/**
 * The turns that the chunk loaders of the players have in each tick, taken right before it. What a player loads and gets depends only on where he stands and on which chunks are there, and both are known a moment before the tick
 * as well. The tick then only asks whether something has changed since ({@link Stops}), and goes through the queues of those for whom it has.
 *
 * <ul>
 * <li>{@code kinds.land}: the server thread does it itself, in the time in which it waits for the tick. In small slices, between two of them it looks for packets and tasks. A tick that has no time before it does all of it itself.</li>
 * <li>{@code kinds.land.helper}: another thread does it ({@link KindThread}), so it also happens before a tick that follows the last one at once. It finds out what a player gets and writes his tickets. The rest is up to the
 * tick, at Paper's place: that he is told of his chunks, that loading begins, and every event. Nobody wakes it: it sleeps until shortly before the next tick by its own clock. Off by default: with 150 fighters the tick
 * was 0.18 ms shorter with it and 0.34 with the server thread's own turns, as telling the players is most of the work. But with those the server thread has not less to do: they only take it out of the tick.</li>
 * </ul>
 *
 * <p>Whoever works on a loader has claimed it ({@link Claim}). A player who comes into another chunk meanwhile, leaves or dies is dealt with at once, and at most waits until the helper is done with him. When the first level
 * begins to tick the helper stops, and those that it has not come to have their turns in the tick.</p>
 *
 * <p>Not at all while a plugin listens for the chunks that players get, because it can do anything with other players then; while {@link LandPace} holds chunks back; and for a level that runs as several areas, which have
 * their own threads for it.</p>
 */
public final class LandAhead {

    public static final Switch SWITCH = Switch.of("kinds.land", true, Kinds.SWITCH);
    public static final Switch HELPER = Switch.of("kinds.land.helper", false, SWITCH);

    /** Up to three milliseconds before the tick the loaders have their turns between two ticks: {@code MinecraftServer.weft$chunkLoaders}. Those are asked with the time at which it is, these with that of the tick. So these come after them. */
    private static final long LATEST_TURN = 3_000_000L;
    /** So long before the tick the server thread begins. */
    private static final long LEAD = Math.clamp(Long.getLong("weft.kinds.land.leadMicros", 3000L), 100L, LATEST_TURN / 1000L) * 1000L;
    /** The same for the helper. */
    private static final long HELPER_LEAD = Math.clamp(Long.getLong("weft.kinds.land.helperLeadMicros", 2000L), 100L, LATEST_TURN / 1000L) * 1000L;
    /** The server thread leaves this alone: a slice that begins then would make the tick late. */
    private static final long MARGIN = 300_000L;
    private static final long SLICE = 50_000L;

    /** So often the helper looks whether the tick is over that takes longer than it thought. */
    private static final long NAP = 500_000L;
    private static final long LONG_NAP = 5_000_000L;
    private static final long NAPS = 100_000_000L;
    private static final long AWAKE = 1_000_000_000L;

    private static final Logger LOGGER = LogUtils.getLogger();
    /** Ticks per line in the log, 0 for none. */
    private static final int LOG = Math.max(0, Integer.getInteger("weft.kinds.land.log", 0));

    /** The chunk loader of a player. */
    public abstract static class Loader extends Claim {

        /** What went wrong while the helper worked on it. Whoever runs the player throws it when his turn comes in the tick, as if it had been its own, and not where something happens to the player before. */
        @Nullable
        public Throwable weft$failed;

        /**
         * His turn in the next tick, up to what others can see of it.
         *
         * @param time of the tick
         * @param beside whether this is the helper
         * @return false if nothing has happened, and the tick does all of it
         */
        protected abstract boolean weft$ahead(long time, boolean beside);

        /** Server thread, after its own {@link #weft$ahead}: the rest of the turn, up to a chunk that can only be sent in the tick. */
        protected abstract void weft$tellAhead();
    }

    /** What comes before one tick. */
    static final class Round {

        final Loader[] loaders;
        final int count;
        /** When the tick is going to begin. */
        final long time;
        /** From then on until the one after it. */
        final long length;

        Round(final Loader[] loaders, final int count, final long time, final long length) {
            this.loaders = loaders;
            this.count = count;
            this.time = time;
            this.length = length;
        }
    }

    /** Null as soon as the levels tick. Written by the server thread. */
    @Nullable
    private static volatile Round round;
    /** The helper is in a round. It says so first and looks then whether the round is still open. */
    private static volatile boolean inside;
    /** The helper waits to be woken. */
    private static volatile boolean sleeps;
    /** Written by the server thread, and by whoever stops the server. */
    @Nullable
    private static volatile KindThread helper;
    private static volatile boolean stopped;

    // server thread
    private static int next; // the loader in the round that comes next, if the server thread does it itself
    private static int ticks;
    private static long lastCpu;

    // for the log
    private static final LongAdder AHEAD = new LongAdder(); // turns
    private static final LongAdder TOLD = new LongAdder(); // of them nothing was left for the tick but to tell
    private static final LongAdder CROSSED = new LongAdder(); // the player came into another chunk, or left
    private static final LongAdder PROGRESSED = new LongAdder(); // something new was there
    private static final LongAdder IN_TICK = new LongAdder(); // turns that were not taken ahead
    private static final LongAdder CHUNKS = new LongAdder();
    private static final LongAdder WAITS = new LongAdder();
    private static final LongAdder WAITED = new LongAdder();
    private static final LongAdder ENTERED = new LongAdder(); // rounds that the helper has come to
    private static int rounds;
    private static int closedEarly; // rounds that the helper was still in when the levels began to tick
    private static volatile long helperTook;
    private static volatile long helperCpu;

    private LandAhead() {
    }

    // ---- server thread

    /** The tick is over. */
    public static void open(final MinecraftServer server) {
        if (LOG != 0 && ++ticks % LOG == 0) {
            log();
        }
        round = null;
        if (!SWITCH.on() || stopped || LandPace.isHeld() || hasListeners()) {
            return;
        }
        Loader[] loaders = new Loader[server.getPlayerCount()];
        int count = 0;
        for (final ServerLevel level : server.getAllLevels()) {
            if (level.weft$areas.isDivided() && level.weft$areas.all().size() > 2) { // one with land, and the one of the players in land that is not loaded
                continue;
            }
            for (final ServerPlayer player : level.players()) {
                final Loader loader = player.moonrise$getChunkLoader();
                if (loader != null) {
                    if (count == loaders.length) {
                        loaders = Arrays.copyOf(loaders, count + 16);
                    }
                    loaders[count++] = loader;
                }
            }
        }
        if (count != 0) {
            open(new Round(loaders, count, server.weft$nextTickTime(), server.tickRateManager().nanosecondsPerTick()));
        }
    }

    static void open(final Round next) {
        LandAhead.next = 0;
        ++rounds;
        round = next;
        if (!HELPER.on()) {
            return;
        }
        final KindThread thread = helper;
        if (thread == null) {
            start();
        } else if (sleeps) {
            sleeps = false;
            LockSupport.unpark(thread);
        }
    }

    /** One of them could do anything, to the players after him too. */
    private static boolean hasListeners() {
        return PlayerChunkLoadEvent.getHandlerList().getRegisteredListeners().length != 0 || PlayerChunkUnloadEvent.getHandlerList().getRegisteredListeners().length != 0;
    }

    private static boolean isHelped() {
        return HELPER.on();
    }

    /**
     * Between two ticks, when there is nothing else to do: a few turns.
     *
     * @return whether some were taken. Then there may be something else to do by now
     */
    public static boolean step() {
        final Round mine = round;
        if (mine == null || next >= mine.count || isHelped()) {
            return false;
        }
        final long left = mine.time - System.nanoTime();
        if (left > LEAD || left < MARGIN) {
            return false;
        }
        if (hasListeners()) { // since the round was opened: a plugin was enabled between the ticks. The rest has its turns in the tick
            round = null;
            return false;
        }
        final long start = Timings.start();
        final long until = System.nanoTime() + SLICE;
        do {
            serve(mine.loaders[next++], mine.time);
        } while (next < mine.count && System.nanoTime() < until);
        Timings.endPause(start);
        return true;
    }

    /** How long the server thread may sleep of this time, so that it is awake for {@link #step}. */
    public static long sleep(final long nanos) {
        final Round mine = round;
        if (mine == null || next >= mine.count || isHelped()) {
            return nanos;
        }
        final long left = mine.time - LEAD - System.nanoTime();
        return left > 0L ? Math.min(nanos, left) : nanos;
    }

    private static void serve(final Loader loader, final long time) {
        if (!loader.weft$tryAhead()) {
            return;
        }
        boolean done = false;
        try {
            done = loader.weft$ahead(time, false);
        } finally {
            if (done) {
                loader.weft$done(); // before the rest: that can bring us back to the same player
            } else {
                loader.weft$giveBack();
            }
        }
        if (done) {
            AHEAD.increment();
            loader.weft$tellAhead();
        }
    }

    /** The first level begins to tick. From now on nobody works ahead. */
    public static void close() {
        round = null;
        if (inside) {
            ++closedEarly;
            await(() -> !inside);
        }
    }

    /** Any thread that runs a player, and never with a lock of the chunk system: the helper may need it. */
    static void await(final BooleanSupplier isOver) {
        if (isOver.getAsBoolean()) {
            return;
        }
        if (Weft.VERIFY) {
            final Here here = Here.orNull();
            Verify.check("kinds.land.locks", here == null || here.locks == 0, () -> "waits for the helper with a lock that it may need");
        }
        final long start = System.nanoTime();
        Claim.spin(isOver);
        WAITS.increment();
        WAITED.add(System.nanoTime() - start);
    }

    private static void start() {
        final KindThread thread = new KindThread(LandAhead::help, "Weft Land Helper");
        helper = thread;
        thread.start();
    }

    /** The server stops: any thread. Afterwards nobody works ahead any more. */
    public static void stop() {
        if (!SWITCH.enabled()) {
            return;
        }
        stopped = true;
        final KindThread thread = helper;
        if (thread != null) {
            LockSupport.unpark(thread);
        }
        round = null;
        await(() -> !inside);
    }

    // ---- the helper

    private static void help() {
        long expected = System.nanoTime(); // the time to look for a round
        Round done = null;
        while (!stopped) {
            final Round mine = round;
            if (mine != null && mine != done) {
                final long left = mine.time - HELPER_LEAD - System.nanoTime();
                if (left > 0L) {
                    doze(left);
                    continue;
                }
                through(mine);
                done = mine;
                expected = nextLook(mine.time, mine.length, System.nanoTime());
                continue;
            }
            final long now = System.nanoTime();
            if (now - expected < 0L) {
                doze(expected - now);
            } else if (now - expected < AWAKE) {
                LockSupport.parkNanos(now - expected < NAPS ? NAP : LONG_NAP);
            } else {
                done = null; // it holds on to players who may be gone
                sleeps = true;
                if (round == null && !stopped) {
                    LockSupport.park();
                }
                sleeps = false;
                expected = System.nanoTime();
            }
        }
    }

    /** Sleeps for a part of this time, the caller looks again then. A long sleep in one piece ends late, on macOS by a tenth of it: that is more than {@link #HELPER_LEAD}, and the tick would have begun. */
    private static void doze(final long nanos) {
        LockSupport.parkNanos(nanos > 1_000_000L ? nanos - nanos / 4L : nanos);
    }

    /**
     * When to look for the round after this one: shortly before its tick. If the server is behind, that one begins as soon as this one is over and not by the clock, so it is looked for from now on.
     *
     * @param length of a tick, and not the time since the last round that the helper has come to: after one that it has missed it would miss every other one
     */
    static long nextLook(final long time, final long length, final long now) {
        final long next = time - HELPER_LEAD + Math.clamp(length, 1_000_000L, NAPS);
        return next - now > 0L ? next : now;
    }

    /** All players whom nobody else has, until the tick begins. */
    static void through(final Round mine) {
        final long start = System.nanoTime();
        ENTERED.increment();
        inside = true;
        try {
            for (int i = 0; i < mine.count && round == mine; ++i) {
                final Loader loader = mine.loaders[i];
                if (loader.weft$tryAhead()) {
                    help(loader, mine.time);
                }
            }
        } finally {
            inside = false;
        }
        if (LOG != 0) {
            helperTook += System.nanoTime() - start;
            helperCpu = ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime();
        }
    }

    private static void help(final Loader loader, final long time) {
        boolean done = true;
        try {
            final long now = System.nanoTime();
            done = loader.weft$ahead(now - time > 0L ? now : time, true);
        } catch (final Throwable thrown) {
            loader.weft$failed = thrown;
            LOGGER.error("A chunk loader has failed ahead of the tick", thrown); // the player can be gone before his turn comes
        } finally {
            if (done) {
                loader.weft$done();
            } else {
                loader.weft$giveBack();
            }
        }
        if (done) {
            AHEAD.increment();
        }
    }

    /** Whether the helper may go on with something that can also be done later. */
    public static boolean isOpen() {
        return round != null;
    }

    // ---- for the log and the checks

    /** In the tick: a turn that was taken ahead, and whether the tick has to go on with it because something new was there. */
    public static void counted(final boolean isNew) {
        (isNew ? PROGRESSED : TOLD).increment();
    }

    public static void crossed() {
        CROSSED.increment();
    }

    /** In the tick: a turn that was not taken ahead. */
    public static void inTick() {
        IN_TICK.increment();
    }

    public static void chunks(final int count) {
        CHUNKS.add(count);
    }

    private static void log() {
        final long cpu = helperCpu;
        final long ahead = AHEAD.sumThenReset();
        final long told = TOLD.sumThenReset();
        final long crossed = CROSSED.sumThenReset();
        final long progressed = PROGRESSED.sumThenReset();
        final long inTick = IN_TICK.sumThenReset();
        final long chunks = CHUNKS.sumThenReset();
        final long waits = WAITS.sumThenReset();
        final long waited = WAITED.sumThenReset();
        final long entered = ENTERED.sumThenReset();
        if (ahead + inTick != 0L) {
            LOGGER.info(String.format(Locale.ROOT, "[weft-land] %d ticks, %d rounds (%s): turns ahead %d, of them complete %d, again because of another chunk %d, because of something new %d; only in the tick %d; "
                    + "chunks ahead %d, %.2f per turn; waited %d times, %.1f us; rounds cut off %d; helper %.1f us per tick, %.1f us of a processor, in %d rounds",
                LOG, rounds, isHelped() ? "helper" : SWITCH.on() ? "server thread" : "off", ahead, told, crossed, progressed, inTick, chunks, ahead == 0L ? 0.0 : (double)chunks / ahead, waits, waited / 1.0E3, closedEarly,
                helperTook / 1.0E3 / LOG, (cpu - lastCpu) / 1.0E3 / LOG, entered));
        }
        lastCpu = cpu;
        helperTook = 0L; // not exact: the helper may be adding to it
        rounds = 0;
        closedEarly = 0;
    }
}
