package weft.lane;

import com.mojang.logging.LogUtils;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import weft.area.Area;
import weft.area.Here;

/**
 * For looking into long ticks: {@code -Dweft.lane.longwaits=<ms>} writes a line for each tick in which the server thread has waited for areas for so long in all, with the longest of these waits and
 * what the thread of that area was doing 0.2 ms after it began. Main thread only.
 */
public final class LongWaits {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long LEAST = Math.max(0L, Long.getLong("weft.lane.longwaits", 0L)) * 1_000_000L;
    private static final boolean ON = LEAST != 0L;
    private static final int FRAMES = 24;
    private static final String OTHERS = "listeners and tasks";

    /** How many waits, and how many nanoseconds, by the part of the tick. */
    private static final Map<String, long[]> PARTS = new LinkedHashMap<>();
    private static String part = OTHERS;
    private static long sum;
    private static long longest;
    private static String who = "";
    /** Of the wait that goes on. */
    private static String stack;

    private LongWaits() {
    }

    /** What the main thread is about to do, or null if it is over. */
    public static void part(final String name) {
        part = name == null ? OTHERS : name;
    }

    /** Before the main thread sleeps, and each time that it wakes up without a result. */
    static void look(final Area area) {
        if (!ON || stack != null) {
            return;
        }
        final Here runner = area.runner();
        if (runner == null) {
            stack = "nobody runs it";
            return;
        }
        final StringBuilder text = new StringBuilder(runner.thread.getName()).append(' ').append(runner.thread.getState()).append(" at ");
        final StackTraceElement[] frames = runner.thread.getStackTrace();
        for (int i = 0; i < Math.min(FRAMES, frames.length); ++i) {
            final String owner = frames[i].getClassName();
            text.append(i == 0 ? "" : " < ").append(owner.substring(owner.lastIndexOf('.') + 1)).append('.').append(frames[i].getMethodName()).append(':').append(frames[i].getLineNumber());
        }
        stack = text.toString();
    }

    static void waited(final Area area, final long nanos) {
        if (!ON) {
            return;
        }
        final long[] sums = PARTS.computeIfAbsent(part, unused -> new long[2]);
        ++sums[0];
        sums[1] += nanos;
        sum += nanos;
        if (nanos > longest) {
            longest = nanos;
            who = part + ", " + area + " with " + area.players().size() + " players, " + area.entities().weft$entities().size() + " entities and " + area.tickers().size() + " block entities"
                + (stack == null ? "" : ", " + stack);
        }
        stack = null;
    }

    /** The areas of a tick are over. */
    public static void endTick(final int tick) {
        if (sum == 0L) {
            return;
        }
        if (sum >= LEAST) {
            final StringBuilder parts = new StringBuilder();
            PARTS.forEach((name, sums) -> parts.append(String.format(Locale.ROOT, "%s %d times %.2f ms, ", name, sums[0], sums[1] / 1e6)));
            LOGGER.info(String.format(Locale.ROOT, "[weft-waits] tick %d: the server thread has waited %.2f ms for areas (%slongest %.2f ms): %s", tick, sum / 1e6, parts, longest / 1e6, who));
        }
        PARTS.clear();
        sum = longest = 0L;
        who = "";
    }
}
