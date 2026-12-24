package weft.lane;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.Logger;
import weft.area.Area;
import weft.area.Areas;
import weft.area.Here;

/**
 * What the lane costs the other cores: how often they call, how long they stand still, and how long the main thread waits for them. Everything is only written where
 * somebody waits anyway. {@code /weft lane} shows what has come together since the last time.
 */
public final class LaneStats {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** Every so many ticks with areas the numbers go to the log, and start again. */
    private static final int REPORT = Integer.getInteger("weft.lane.report", 0);

    // area threads
    private static final LongAdder CALLS = new LongAdder();
    private static final LongAdder WAITED = new LongAdder();
    private static final LongAdder RESTS = new LongAdder();
    private static final LongAdder RESTED = new LongAdder();
    /** Places that came to a foreign area without {@link Lane#foreign}. */
    private static final Map<String, AtomicInteger> PLACES = new ConcurrentHashMap<>();

    private static final java.util.Set<String> OLD = ConcurrentHashMap.newKeySet();

    private static final LongAdder TURNS = new LongAdder();
    private static final LongAdder MENUS = new LongAdder();

    // main thread
    private static final StackWalker WALKER = StackWalker.getInstance();
    /** The methods of plugins that make everything rest, every 256th time. */
    private static final Map<String, Integer> EXACT = new java.util.HashMap<>();
    private static long reaches;
    private static long reachNanos;
    private static long loans;
    private static long loanNanos;
    private static long exact;
    private static long stale;
    private static long phases;
    private static long packets;
    /** Time in lane turns, without the turns inside of one. */
    private static long served;
    private static long ticks;
    private static long windows;
    /** {@link #windows} for each thread that could run areas. */
    private static long capacity;
    private static long work;

    private LaneStats() {
    }

    /** An area thread has its answer. */
    static void waited(final long nanos) {
        CALLS.increment();
        WAITED.add(nanos);
    }

    /** An area was at rest because the main thread wanted it. */
    public static void rested(final long nanos) {
        RESTS.increment();
        RESTED.add(nanos);
    }

    /** A turn that is code of a plugin. */
    static void wholeTurn() {
        TURNS.increment();
    }

    /** A menu that shows something of another area. */
    static void menu() {
        MENUS.increment();
    }

    static void reached(final long nanos) {
        ++reaches;
        reachNanos += nanos;
    }

    static void lent(final long nanos) {
        ++loans;
        loanNanos += nanos;
    }

    /** All areas rest because code of a plugin uses classes of the server. One time in 256 it is written down who that was. */
    static void exact() {
        if ((++exact & 255L) == 0L) {
            final String who = WALKER.walk(frames -> frames.filter(frame -> !frame.getClassName().startsWith("weft.")).findFirst().map(frame -> frame.getClassName() + "." + frame.getMethodName()).orElse("?"));
            EXACT.merge(who, 1, Integer::sum);
        }
    }

    /** All areas rest because a plugin has kept an item or something else that does not know to whom it belongs. */
    static void stale() {
        ++stale;
        if (Areas.VERIFY) {
            final StackTraceElement[] stack = new Throwable().getStackTrace();
            if (OLD.add(stack.length > 4 ? stack[3] + " " + stack[4] : "?")) {
                LOGGER.warn("[weft-lane] an old mirror is used", new Throwable());
            }
        }
    }

    /** A part of the tick of an area ran here, because it calls for too many events. */
    static void phase() {
        ++phases;
    }

    static void served(final long nanos) {
        served += nanos;
    }

    /**
     * The areas of a tick are done. Main thread.
     *
     * @param window how long they took together
     * @param threads how many threads ran them
     * @param nanos the sum of their ticks, with the time in which they waited
     */
    public static void areas(final long window, final int threads, final long nanos) {
        ++ticks;
        windows += window;
        capacity += window * threads;
        work += nanos;
        if (REPORT > 0 && ticks >= REPORT) {
            describe().forEach(line -> LOGGER.info("[weft-lane] {}", line));
        }
    }

    /** Packets of areas for a channel that belongs to a plugin. */
    static void packets(final int count) {
        packets += count;
    }

    /** Each place in the code is written to the log once with {@link Areas#VERIFY}, and counted always. */
    static void borrowed(final Here here, final Area area, final Object what) {
        final StackTraceElement[] stack = new Throwable().getStackTrace();
        String place = "?";
        for (final StackTraceElement frame : stack) {
            final String owner = frame.getClassName();
            if (!owner.startsWith("weft.area.") && !owner.startsWith("weft.lane.")) {
                place = what + " in " + owner.substring(owner.lastIndexOf('.') + 1) + "." + frame.getMethodName() + ":" + frame.getLineNumber();
                break;
            }
        }
        if (PLACES.computeIfAbsent(place, unused -> new AtomicInteger()).getAndIncrement() == 0 && Areas.VERIFY) {
            final Throwable where = new Throwable();
            where.setStackTrace(stack);
            LOGGER.warn("[weft-lane] {} of {} in {} writes {}: {} should use Lane.foreign", here.turn, here, here.area, area, place, where);
        }
    }

    public static long calls() {
        return CALLS.sum();
    }

    /** Main thread. */
    public static List<String> describe() {
        final List<String> lines = new ArrayList<>();
        final long calls = CALLS.sumThenReset();
        final long rests = RESTS.sumThenReset();
        final long waited = WAITED.sumThenReset();
        final long rested = RESTED.sumThenReset();
        if (ticks != 0L) {
            lines.add(String.format(Locale.ROOT, "%d ticks, areas run %.3f ms of each, main serves %.3f ms of that; of the time of all threads there: at work %.1f%%, waiting for main %.1f%%, at rest for others %.1f%%, without an area %.1f%%", ticks,
                windows / 1e6 / ticks, served / 1e6 / ticks, share(work - waited - rested), share(waited), share(rested), share(capacity - work)));
        }
        lines.add(String.format(Locale.ROOT, "calls %d, a caller waits %.2f us; areas at rest for others %d times, %.2f us each", calls, us(waited, calls), rests, us(rested, rests)));
        lines.add(String.format(Locale.ROOT, "main reached %d areas, waiting %.2f us each; lent %d, %.2f us each; all at rest for server classes in a plugin %d times, for old mirrors %d", reaches, us(reachNanos, reaches), loans, us(loanNanos, loans), exact, stale));
        lines.add(String.format(Locale.ROOT, "whole turns on main %d, menus of other areas %d, parts of a tick with many events %d, packets for channels of plugins %d", TURNS.sumThenReset(), MENUS.sumThenReset(), phases, packets));
        EXACT.entrySet().stream().sorted(Comparator.comparingInt(entry -> -entry.getValue())).limit(8).forEach(entry -> lines.add("  uses server classes: " + entry.getKey() + " about " + entry.getValue() * 256 + " times"));
        EXACT.clear();
        reaches = reachNanos = loans = loanNanos = exact = stale = phases = packets = served = ticks = windows = capacity = work = 0L;
        PLACES.entrySet().stream().sorted(Comparator.comparingInt(entry -> -entry.getValue().get())).limit(12)
            .forEach(entry -> lines.add("  without foreign: " + entry.getKey() + " " + entry.getValue().get() + " times"));
        return lines;
    }

    private static double share(final long nanos) {
        return capacity == 0L ? 0.0 : 100.0 * nanos / capacity;
    }

    private static double us(final long nanos, final long count) {
        return count == 0L ? 0.0 : nanos / 1000.0 / count;
    }
}
