package weft;

import com.mojang.logging.LogUtils;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import org.slf4j.Logger;

/** Counts how often a fast path and Paper's original path agreed. Only used when {@link Weft#VERIFY} is on. */
public final class Verify {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int LOGGED_PER_CHECK = 10;
    private static final Map<String, Counter> COUNTERS = new ConcurrentHashMap<>();

    private static final class Counter {
        final LongAdder checked = new LongAdder();
        final LongAdder different = new LongAdder();
    }

    private Verify() {
    }

    public static void check(final String what, final boolean same, final Supplier<String> detail) {
        final Counter counter = COUNTERS.computeIfAbsent(what, key -> new Counter());
        counter.checked.increment();
        if (same) {
            return;
        }
        counter.different.increment();
        if (counter.different.sum() <= LOGGED_PER_CHECK) {
            LOGGER.error("[weft-verify] {} differs: {}", what, detail.get());
        }
    }

    /** One JSON object: {"name":{"checked":n,"different":n},...} */
    public static String json() {
        final StringBuilder out = new StringBuilder("{");
        for (final Map.Entry<String, Counter> entry : new TreeMap<>(COUNTERS).entrySet()) {
            if (out.length() > 1) {
                out.append(',');
            }
            out.append('"').append(entry.getKey()).append("\":{\"checked\":").append(entry.getValue().checked.sum())
                .append(",\"different\":").append(entry.getValue().different.sum()).append('}');
        }
        return out.append('}').toString();
    }
}
