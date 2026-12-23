package weft.engine;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.Logger;
import weft.Switch;
import weft.Weft;

/**
 * One use of the engine: its switch, its statistics, and whether it was turned off after an error. All fields except
 * {@link #aborts} belong to the main thread.
 */
public final class Feature {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final List<Feature> ALL = new ArrayList<>();

    public final Switch flag;
    /** Items for which a worker had no answer. */
    public final LongAdder aborts = new LongAdder();

    private final long[] recentWaits = new long[1024];
    private boolean tripped;
    private long phases;
    private long items;
    private long wall;
    private long busy;
    private long wait;

    private Feature(final Switch flag) {
        this.flag = flag;
    }

    /** On by default, but only together with {@code -Dweft.engine=true}. */
    public static Feature of(final String name) {
        final Feature feature = new Feature(Switch.of(name, true));
        Weft.register(name, feature.enabled());
        synchronized (ALL) {
            ALL.add(feature);
        }
        return feature;
    }

    static List<Feature> all() {
        synchronized (ALL) {
            return List.copyOf(ALL);
        }
    }

    /** Whether to maintain the state that this feature relies on. A constant for the JIT. */
    public boolean enabled() {
        return WeftEngine.SWITCH.enabled() && this.flag.enabled();
    }

    /** Whether to open a phase now. */
    public boolean on() {
        return this.enabled() && WeftEngine.SWITCH.on() && this.flag.on() && !this.tripped;
    }

    boolean isTripped() {
        return this.tripped;
    }

    /** A phase failed. Nothing in the world was changed, the caller runs the original code from now on. */
    void trip(final Throwable failure) {
        this.tripped = true;
        LOGGER.error("Turning off the parallel feature {} until the next restart", this.flag.name(), failure);
    }

    void record(final int size, final long busyNanos, final long wallNanos, final long waitNanos) {
        this.recentWaits[(int)(this.phases % this.recentWaits.length)] = waitNanos;
        ++this.phases;
        this.items += size;
        this.wall += wallNanos;
        this.busy += busyNanos;
        this.wait += waitNanos;
    }

    /** Average time per phase, and how long the main thread waited for the last worker. */
    String describe() {
        if (this.phases == 0L) {
            return this.flag.name() + (this.enabled() ? ": no phase yet" : ": off");
        }
        final long[] waits = Arrays.copyOf(this.recentWaits, (int)Math.min(this.phases, this.recentWaits.length));
        Arrays.sort(waits);
        return String.format(
            Locale.ROOT, "%s%s: %d phases, %d items each, work %.1f us, took %.1f us, waited %.1f us (p99 %.1f, max %.1f), %d aborts",
            this.flag.name(), this.tripped ? " (turned off after an error)" : "", this.phases, this.items / this.phases,
            this.busy / 1.0e3 / this.phases, this.wall / 1.0e3 / this.phases, this.wait / 1.0e3 / this.phases,
            waits[(int)(waits.length * 0.99)] / 1.0e3, waits[waits.length - 1] / 1.0e3, this.aborts.sum()
        );
    }
}
