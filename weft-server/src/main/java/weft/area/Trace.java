package weft.area;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import weft.Weft;

/**
 * What each thread did in each tick, for looking at it afterwards: {@code -Dweft.areas.trace=file}. One line per tick: number, threads, start of the areas, barrier, end of the tick, and then for every area
 * what it was expected to cost, on which thread it ran, its start and its end, and the last three again behind a + if its second half came later. All in microseconds since the start of the tick. {@code scripts/trace.py} reads it.
 */
public final class Trace {

    private static final String FILE = System.getProperty("weft.areas.trace");
    public static final boolean ON = FILE != null && Weft.TIMINGS;
    private static final StringBuilder TEXT = new StringBuilder();

    private static long tickStart;
    private static final int EVERY = 200;
    private static int ticks;
    private static boolean inTick;
    private static Runnable waiting;
    private static long areasStart;

    private Trace() {
    }

    /** Main thread, before the clock of the tick starts. */
    public static void startTick() {
        if (TEXT.length() > 1 << 18) {
            flush();
        }
        tickStart = System.nanoTime();
        inTick = true;
    }

    static void startAreas() {
        areasStart = System.nanoTime();
    }

    /** The barrier. What is written about it waits for the end of the tick, so that it is not part of its time. */
    static void endAreas(final int tick, final Area[] areas, final long[] expected) {
        final long now = System.nanoTime();
        waiting = () -> write(tick, now, areas, expected);
    }

    private static void write(final int tick, final long now, final Area[] areas, final long[] expected) {
        TEXT.append('\n').append(tick).append(' ').append(Crew.parallelism()).append(' ').append(micros(areasStart)).append(' ').append(micros(now));
        for (int i = 0; i < areas.length; ++i) {
            final Area area = areas[i];
            TEXT.append(' ').append(area.id).append(',').append(expected[i] / 1000L).append(',').append(area.ranOn).append(',').append(micros(area.startedAt)).append(',')
                .append(micros(area.startedAt + area.took));
            if (area.tookSecond != 0L) {
                TEXT.append(" +").append(area.secondOn).append(',').append(micros(area.secondAt)).append(',').append(micros(area.secondAt + area.tookSecond));
            }
            marks(area);
        }
    }

    public static void endTick(final long took) {
        inTick = false;
        if (waiting != null) {
            waiting.run();
            waiting = null;
        }
        if (++ticks % EVERY == 0) {
            calls("weft-calls", CALLS);
            calls("weft-tasks", TASKS);
        }
        TEXT.append(" T").append(took / 1000L);
    }

    // ---- calls for the main thread

    /** Per event, or per place in the code: how many calls, how many nanoseconds the callers stood, the longest one. */
    private static final java.util.concurrent.ConcurrentHashMap<String, long[]> CALLS = new java.util.concurrent.ConcurrentHashMap<>();

    /** The same for what the server thread does while no area runs. */
    private static final java.util.concurrent.ConcurrentHashMap<String, long[]> TASKS = new java.util.concurrent.ConcurrentHashMap<>();

    public static void call(final Object what, final long waited) {
        add(CALLS, what, waited);
    }

    /** Server thread: what took so long. */
    public static void task(final Object what, final long since) {
        if (ON && inTick && !Here.onAreaThread() && !AreaRun.isBeside()) {
            add(TASKS, what, System.nanoTime() - since);
        }
    }

    /** A task that shows up in {@link #task} when it runs. */
    public static Runnable named(final Runnable task) {
        return !ON ? task : () -> {
            final long start = System.nanoTime();
            task.run();
            task(task, start);
        };
    }

    private static void add(final java.util.Map<String, long[]> to, final Object what, final long took) {
        final String name = what instanceof final String text ? text : what instanceof final org.bukkit.event.Event event ? event.getEventName() : what.getClass().getName().replaceAll("[$][$]Lambda.*", "()");
        to.compute(name, (key, before) -> {
            final long[] sums = before == null ? new long[3] : before;
            ++sums[0];
            sums[1] += took;
            sums[2] = Math.max(sums[2], took);
            return sums;
        });
    }

    private static void calls(final String title, final java.util.Map<String, long[]> all) {
        all.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue()[1], a.getValue()[1])).limit(16).forEach(entry -> com.mojang.logging.LogUtils.getLogger().info(
            "[{}] {}: {} per tick, {} us each, {} us per tick, longest {} us", title, entry.getKey(), entry.getValue()[0] / (double)EVERY, entry.getValue()[1] / entry.getValue()[0] / 1000L, entry.getValue()[1] / 1000L / EVERY,
            entry.getValue()[2] / 1000L));
        all.clear();
    }

    // ---- by whoever runs an area: where the time goes in one that takes long

    /** In {@link Area#marks}: CPU time, time in calls, then the steps of the tick. */
    static final String[] MARKS = {"cpu", "calls", "scheduled", "loader", "chunks", "tracker", "blockevents", "entities", "blockentities", "second"};
    private static final long LONG = Long.getLong("weft.areas.trace.longMicros", 2_000L) * 1_000L;

    static void begin(final Here here, final Area area) {
        if (ON) {
            if (area.marks == null) {
                area.marks = new long[MARKS.length + 1];
            }
            java.util.Arrays.fill(area.marks, 0L);
            area.marks[0] = -java.lang.management.ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime();
            area.marks[1] = -here.waited;
            area.marks[MARKS.length] = System.nanoTime();
        }
    }

    /** The step with this number is over. */
    static void mark(final Area area, final int step) {
        if (ON) {
            final long now = System.nanoTime();
            area.marks[step] = now - area.marks[MARKS.length];
            area.marks[MARKS.length] = now;
        }
    }

    static void end(final Here here, final Area area) {
        if (ON) {
            area.marks[0] += java.lang.management.ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime();
            area.marks[1] += here.waited;
        }
    }

    private static void marks(final Area area) {
        if (area.took > LONG && area.marks != null) {
            TEXT.append(" *").append(area.id);
            for (int i = 0; i < MARKS.length; ++i) {
                TEXT.append(',').append(area.marks[i] / 1000L);
            }
        }
    }

    private static long micros(final long time) {
        return (time - tickStart) / 1000L;
    }

    public static void flush() {
        try (final Writer out = Files.newBufferedWriter(Path.of(FILE), java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND)) {
            out.append(TEXT);
        } catch (final IOException thrown) {
            throw new UncheckedIOException(thrown);
        }
        TEXT.setLength(0);
    }
}
