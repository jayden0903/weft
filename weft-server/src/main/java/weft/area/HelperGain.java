package weft.area;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.Locale;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import weft.Switch;
import weft.Weft;
import weft.engine.Processors;
import weft.net.LoopWaits;

/**
 * Whether the other threads are good for anything at all, and how many of them. What they cost shows in many places: listeners that find cold caches, packets for a plugin one by one, a server thread that
 * waits for the end of a turn, network threads and the garbage collector that find no free processor. So it is measured where all of that is in: the whole tick, with the code of plugins and tasks, and
 * beside it how long the network threads wait and what the threads of the tick use. Blocks of ticks in the usual way are compared with blocks with another number of threads, see {@link BlockTrial}; {@link
 * HelperChoice} says which number is tried when, and which one stays.
 *
 * <p>While there is hardly anything to do all of them sleep, and nothing is tried.</p>
 *
 * <p>While nobody helps the levels are not divided either: the server thread ticks them one after the other, in Paper's order and with Paper's random numbers, as if areas were off. So a trial against none
 * says what areas and teams are good for, all together, and a server that has nothing from them does not pay for them. With helpers the result of a tick does not depend on how many they are.</p>
 *
 * <p>{@link TeamGain} asks the same for one area and its team; it only looks at the area, and only if a team could run there. A trial here waits until none of those is under way.</p>
 *
 * <p>Server thread only.</p>
 */
public final class HelperGain {

    private static final Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final Switch SWITCH = Defaults.GAIN;
    /** Off: they also stay awake while a tick has nothing to do. */
    private static final Switch REST = Switch.of("areas.gain.rest", true);
    /** Off: all of them or none. */
    private static final Switch NUMBER = Switch.of("areas.gain.number", true);
    /** Off: a trial goes on to its end whatever it costs. */
    private static final Switch SHORT = Switch.of("areas.gain.short", true);
    /** Off: the server thread begins alone, and others help after a trial has shown that it brings something. On: they are there from the start on, and go where they hinder. */
    private static final Switch FIRST = Switch.of("areas.gain.first", true);
    private static final boolean EAGER = FIRST.enabled();
    /** Off: the levels are divided also while nobody helps. */
    private static final Switch WHOLE = Switch.of("areas.gain.whole", true);
    /** Every answer, not only another one. */
    static final boolean LOG = Boolean.getBoolean("weft.areas.gain.log");

    /** For tests: another number every so many ticks, whatever it brings. Levels are divided and united all the time then. */
    private static final int SHUFFLE = Integer.getInteger("weft.areas.gain.shuffle", 0);

    private static final int CYCLE = BlockTrial.CYCLE;
    private static final int AGAIN = Integer.getInteger("weft.areas.gain.again", 1200);
    /** Ticks until a number is tried again at first, and at most. */
    private static final int SOON = Math.max(CYCLE, AGAIN / 8);
    private static final int SELDOM = 16 * AGAIN;
    /** The load is another one: what was measured does not count any more. */
    private static final double OTHER = 1.6;
    /** So many cycles in a row, so that a short fight does not count. */
    private static final int OTHER_CYCLES = 5;
    /** Between two trials the network threads and the limit of the system are looked at every so many ticks. */
    private static final int WATCH = 200;
    /** Nanoseconds that a network thread has to wait longer than in the last trial, and that the system stops the server in a tick, until that is a reason for another trial. */
    private static final double LATER = 100_000.0;
    private static final double STOPPED = 500_000.0;
    /** Nanoseconds. While ticks are shorter and nobody helps nobody asks where the players are. */
    private static final double ASKS = 15.0E6;

    private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();

    /** What has been used and waited for up to one moment. Not what the compiler and the garbage collector use: that changes for other reasons, and by more. */
    private record State(LoopWaits.Reading loops, long used, long stopped) {

        static State now() {
            return new State(LoopWaits.read(), THREADS.isCurrentThreadCpuTimeSupported() ? THREADS.getCurrentThreadCpuTime() + Crew.cpuNanos(THREADS) : 0L, Processors.stoppedNanos());
        }
    }

    private static final boolean FEW = Defaults.areFew(Defaults.CORES);
    /** The players are far apart. Only asked with few processors, or if others help from the start on. */
    private static boolean wide;
    /** Nobody was online in the last tick. */
    private static boolean empty;
    private static final HelperChoice CHOICE = new HelperChoice(numbers(), Crew.FIRST, SOON, SELDOM, FEW, EAGER);
    private static final BlockTrial TRIAL = new BlockTrial();
    /** At the beginning and at the end of what counts of each block. */
    private static final State[] STATES = new State[8];
    /** The number that is tried. */
    private static int tried;
    private static boolean tooDear;
    /** A trial is over, and the network threads have not yet said how long they have waited. */
    private static int pending;

    private static final long[] recent = new long[CYCLE];
    private static int seen;
    /** How many players there were at the end of the last cycles. */
    private static final int[] PLAYERS = new int[10];
    /** The middle of the last whole cycle, and what a tick had cost when the number was chosen. */
    private static double middle;
    private static double usual;
    private static int others;
    private static double waited;
    private static State before;
    private static State watched;
    private static int now = Crew.THREADS;
    private static long start;

    private HelperGain() {
    }

    private static int[] numbers() {
        return NUMBER.enabled() && Integer.getInteger("weft.threads") == null ? Defaults.numbers(Defaults.CORES) : new int[]{0, Math.max(1, Crew.FIRST)};
    }

    /** The server thread begins a tick. Before anybody asks whether levels are divided: that must not change in it. */
    public static void begin() {
        if (Crew.THREADS == 0 || !Areas.ENABLED || !SWITCH.enabled() || Weft.SCALE || Weft.AB || weft.team.Team.ALWAYS || OneThread.isOn()) {
            return;
        }
        final int wanted = !SWITCH.on() ? Crew.FIRST : SHUFFLE != 0 ? shuffled(MinecraftServer.currentTick / SHUFFLE) : isEmpty() ? 0 : TRIAL.isRunning() && TRIAL.isOther() ? tried : CHOICE.helpers();
        if (wanted != now && !Crew.isBusy()) {
            now = wanted;
            Crew.use(wanted);
        }
        Areas.stayWhole(now == 0 && WHOLE.on());
        if (TRIAL.isRunning() && TRIAL.inBlock() == BlockTrial.WARM) {
            STATES[2 * TRIAL.block()] = State.now();
        }
        start = System.nanoTime();
    }

    /** Nobody is online. Then others would only cost processor time, on a machine with many servers that counts. Whoever joins has them from the next tick on. */
    private static boolean isEmpty() {
        final MinecraftServer server = MinecraftServer.getServer();
        return EAGER && REST.on() && server != null && server.getPlayerCount() == 0;
    }

    private static int shuffled(final int place) {
        final int[] numbers = numbers();
        return numbers[Math.floorMod((place * 0x9E3779B1) >>> 12, numbers.length)];
    }

    /** {@link OneThread} has run the last ticks alone. How many help is asked again, and what was being measured has a gap: that counts for nothing. */
    static void again() {
        now = -1;
        TRIAL.stop();
        pending = 0;
        tooDear = false;
        seen = 0;
        usual = 0.0;
        others = 0;
        before = watched = null;
    }

    /** In the middle of a tick, when the areas or the levels begin. */
    public static void duringTick() {
        if (TRIAL.isRunning() && TRIAL.inBlock() >= BlockTrial.WARM && STATES[2 * TRIAL.block()] != null) {
            STATES[2 * TRIAL.block()].loops.ask(MinecraftServer.currentTick);
        }
    }

    /** The same for a tick in which no level is divided. What is known about the machine and about calls must not stand still in it: the next trial begins with that. */
    public static void duringWhole() {
        if (Crew.THREADS != 0 && Areas.ENABLED) {
            FullMachine.next();
            weft.lane.HandOver.endAreas(); // nobody calls, so a dear price is forgotten
        }
        duringTick();
    }

    /** All that belongs to the tick is done, also the packets that have come meanwhile. */
    public static void end() {
        if (start == 0L || !SWITCH.on() || SHUFFLE != 0 || OneThread.isOn()) { // then nobody has written when it began
            return;
        }
        final long nanos = System.nanoTime() - start;
        if (isEmpty()) { // nothing to measure, and what was being measured is over
            if (!empty) {
                empty = true;
                CHOICE.begin(); // who comes next may do something else
            }
            TRIAL.stop();
            pending = 0;
            tooDear = false;
            seen = 0;
            middle = usual = 0.0;
            others = 0;
            before = watched = null;
            java.util.Arrays.fill(PLAYERS, 0);
            return;
        }
        empty = false;
        if (TRIAL.isRunning()) {
            inTrial(nanos);
            return;
        }
        if (pending != 0) {
            if (--pending == 0 || areComplete()) {
                pending = 0;
                decide();
            }
            return;
        }
        recent[seen++ % CYCLE] = nanos;
        if (seen % CYCLE == 0) {
            middle = BlockTrial.middle(recent);
            PLAYERS[seen / CYCLE % PLAYERS.length] = MinecraftServer.getServer().getPlayerCount();
            final boolean rested = CHOICE.rests();
            wide = (EAGER || FEW && (middle > ASKS || CHOICE.helpers() != 0)) && Spread.isWide(wide);
            CHOICE.cycle(middle, REST.on(), isCalm(), wide);
            if (rested != CHOICE.rests()) {
                usual = 0.0; // of ticks with another number
                watched = null;
            } else if (usual == 0.0) {
                usual = middle;
            } else {
                others = middle > usual * OTHER || middle * OTHER < usual ? others + 1 : 0;
                if (others >= OTHER_CYCLES) {
                    others = 0;
                    CHOICE.otherLoad(middle > usual);
                    usual = middle;
                }
            }
        }
        if (CHOICE.rests()) {
            return;
        }
        if (seen % WATCH == 0) {
            before = watched;
            watched = State.now();
        } else if (seen % WATCH == CYCLE / 2) { // the threads have answered
            watch();
        }
        final int next = CHOICE.next(middle, Areas.areWhole() || !AreaRun.hasTrial(), isCalm());
        if (next >= 0) {
            tried = next;
            tooDear = false;
            java.util.Arrays.fill(STATES, null);
            TRIAL.start(next > CHOICE.chosen());
        }
    }

    private static void inTrial(final long nanos) {
        final int block = TRIAL.block();
        final boolean last = TRIAL.inBlock() == BlockTrial.BLOCK - 1;
        if (TRIAL.isOther() && SHORT.on() && TRIAL.isTooDear(nanos) && (tried < CHOICE.chosen() || isCalm())) { // while many join more threads are no danger
            tooDear = true;
            TRIAL.stop();
            pending = 1;
            return;
        }
        final boolean over = TRIAL.add(MinecraftServer.currentTick % CYCLE, nanos);
        if (last) {
            STATES[2 * block + 1] = State.now();
        }
        if (over) {
            pending = CYCLE;
        }
    }

    private static boolean areComplete() {
        for (final State state : STATES) {
            if (state != null && !state.loops.isComplete()) {
                return false;
            }
        }
        return true;
    }

    /** Between two trials: others on this machine, more players or a plugin can have taken the processors that were free. */
    private static void watch() {
        if (before == null || watched == null || CHOICE.chosen() == 0) {
            return;
        }
        final LoopWaits.Mean mean = new LoopWaits.Mean();
        mean.add(before.loops, watched.loops);
        if (mean.nanos() > 2.0 * waited + LATER || (double)(watched.stopped - before.stopped) / WATCH > STOPPED) {
            waited = Math.max(waited, mean.nanos());
            CHOICE.otherLoad(false);
        }
    }

    /** Whether about as many players are there as some seconds ago. */
    private static boolean isCalm() {
        int least = Integer.MAX_VALUE;
        int most = 0;
        for (final int players : PLAYERS) {
            least = Math.min(least, players);
            most = Math.max(most, players);
        }
        return most - least <= Math.max(2, most / 20);
    }

    /** Whole ticks are being compared: nothing else is tried out now. */
    static boolean isTrial() {
        return TRIAL.isRunning();
    }

    private static void decide() {
        final int before = CHOICE.chosen();
        final String costs;
        if (tooDear) {
            pay(TRIAL.lost());
            CHOICE.lost(tried, TRIAL.isClear() && isCalm());
            costs = "too slow to go on";
        } else {
            final int blocks = STATES[7] == null ? 1 : 2; // of each way
            final double faster = TRIAL.faster();
            final HelperChoice.Cost usualCost = cost(false, blocks);
            final HelperChoice.Cost otherCost = cost(true, blocks);
            pay((otherCost.tick() - usualCost.tick()) * BlockTrial.others(blocks));
            CHOICE.answer(tried, faster, TRIAL.votes(), usualCost, otherCost, isCalm());
            waited = CHOICE.chosen() == before ? usualCost.waited() : otherCost.waited();
            costs = String.format(Locale.ROOT, "%.2f times as fast, %d of %d for more, %s, before %s", faster, TRIAL.votes(), CYCLE, describe(otherCost), describe(usualCost));
        }
        seen = 0;
        usual = 0.0;
        watched = null;
        if (LOG) {
            LOGGER.info("[weft-areas] {} threads instead of {}: {}. Now {}", tried, before, costs, CHOICE.chosen());
        } else if (CHOICE.chosen() != before) {
            LOGGER.info("[weft-areas] {} threads help the server thread now, {} before", CHOICE.chosen(), before);
        }
    }

    /** In the verify mode trials cost nothing: the more often levels are divided and united, the more is checked. */
    private static void pay(final double nanos) {
        if (!Weft.VERIFY) {
            CHOICE.paid(nanos);
        }
    }

    private static HelperChoice.Cost cost(final boolean other, final int blocks) {
        final LoopWaits.Mean mean = new LoopWaits.Mean();
        double used = 0.0;
        double stopped = 0.0;
        for (int block = 0; block < 4; ++block) {
            final State begun = STATES[2 * block];
            final State over = STATES[2 * block + 1];
            if (BlockTrial.isOther(block) == other && begun != null && over != null) {
                mean.add(begun.loops, over.loops);
                used += over.used - begun.used;
                stopped += over.stopped - begun.stopped;
            }
        }
        return new HelperChoice.Cost(TRIAL.middle(other, blocks), used / (blocks * CYCLE), mean.nanos(), stopped / (blocks * CYCLE));
    }

    private static String describe(final HelperChoice.Cost cost) {
        return String.format(Locale.ROOT, "%.2f ms, uses %.1f ms, network waits %.0f us, stopped %.2f ms", cost.tick() / 1.0E6, cost.used() / 1.0E6, cost.waited() / 1.0E3, cost.stopped() / 1.0E6);
    }

    /** Who runs the ticks at this moment, also in the middle of a trial. */
    static String describe() {
        final int helpers = Crew.parallelism() - 1;
        if (helpers == 0) {
            return "the server thread alone" + (OneThread.isOn() ? "" : isEmpty() ? ", nobody is online" : EAGER && CHOICE.chosen() != 0 ? ", to compare" : EAGER ? ", helpers hindered here" : CHOICE.rests() ? ", there is little to do" : "");
        }
        return "the server thread and " + helpers + (helpers == 1 ? " helper" : " helpers") + (CHOICE.gain() == 0.0 ? "" : String.format(Locale.ROOT, ", %.2f times as fast as alone", CHOICE.gain()));
    }
}
