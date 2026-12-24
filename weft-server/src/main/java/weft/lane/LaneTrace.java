package weft.lane;

import com.mojang.logging.LogUtils;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.bukkit.event.Event;
import org.bukkit.plugin.RegisteredListener;
import org.slf4j.Logger;

/**
 * For measurements: what the lane and the packets of plugins cost, by cause. With {@code -Dweft.lane.trace=<ticks>} so often some lines in the log, all numbers per tick.
 */
public final class LaneTrace {

    private static final int EVERY = Integer.getInteger("weft.lane.trace", 0);
    public static final boolean ON = EVERY > 0;
    private static final Logger LOGGER = LogUtils.getLogger();

    /** Calls, waiting for the main thread until it begins, the main thread at it, waiting after that; or a count and a time. */
    private static final class Sum {
        long count;
        long before;
        long running;
        long after;

        synchronized void add(final long before, final long running, final long after) {
            ++this.count;
            this.before += before;
            this.running += running;
            this.after += after;
        }
    }

    private static final Map<String, Sum> CALLS = new ConcurrentHashMap<>();
    private static final Map<String, Sum> PACKETS = new ConcurrentHashMap<>();
    private static final Map<String, Sum> TIMES = new ConcurrentHashMap<>();
    private static final StackWalker WALKER = StackWalker.getInstance();
    private static int ticks;

    private LaneTrace() {
    }

    static String name(final Object what) {
        if (what instanceof final Event event) {
            return event.getEventName() + Arrays.stream(event.getHandlers().getRegisteredListeners()).map(RegisteredListener::getPlugin).map(plugin -> plugin.getName()).collect(Collectors.toCollection(TreeSet::new));
        }
        return WALKER.walk(frames -> frames.filter(frame -> !frame.getClassName().startsWith("weft.lane.")).limit(2)
            .map(frame -> frame.getClassName().substring(frame.getClassName().lastIndexOf('.') + 1) + "." + frame.getMethodName()).collect(Collectors.joining(" < ")));
    }

    static void call(final String what, final long before, final long running, final long after) {
        CALLS.computeIfAbsent(what, unused -> new Sum()).add(before, running, after);
    }

    public static void packet(final String how, final Object packet) {
        PACKETS.computeIfAbsent(how, unused -> new Sum()).add(0L, 0L, 0L);
        PACKETS.computeIfAbsent(how + " " + (packet == null ? "flush" : packet.getClass().getSimpleName()), unused -> new Sum()).add(0L, 0L, 0L);
    }

    public static void time(final String what, final long nanos) {
        TIMES.computeIfAbsent(what, unused -> new Sum()).add(0L, nanos, 0L);
    }

    /** Main thread, when a tick is over. */
    public static void endTick() {
        if (++ticks % EVERY != 0) {
            return;
        }
        final StringBuilder out = new StringBuilder("{\"ticks\":").append(EVERY);
        write(out, "calls", CALLS, 40);
        write(out, "times", TIMES, 40);
        write(out, "packets", PACKETS, 60);
        LOGGER.info("[weft-trace] {}", out.append('}'));
    }

    private static void write(final StringBuilder out, final String title, final Map<String, Sum> sums, final int most) {
        out.append(",\"").append(title).append("\":{");
        final int[] written = new int[1];
        sums.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue().running + b.getValue().before + b.getValue().count, a.getValue().running + a.getValue().before + a.getValue().count)).limit(most).forEach(entry -> {
            final Sum sum = entry.getValue();
            synchronized (sum) {
                if (sum.count != 0L) {
                    out.append(written[0]++ == 0 ? "" : ",").append('"').append(entry.getKey()).append("\":[").append(per(sum.count, 1.0)).append(',').append(per(sum.before, 1e6)).append(',').append(per(sum.running, 1e6)).append(',')
                        .append(per(sum.after, 1e6)).append(']');
                }
            }
        });
        sums.clear();
        out.append('}');
    }

    private static String per(final long sum, final double unit) {
        return String.format(Locale.ROOT, "%.4f", sum / unit / EVERY);
    }
}
