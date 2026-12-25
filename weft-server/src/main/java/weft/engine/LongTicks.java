package weft.engine;

import com.mojang.logging.LogUtils;
import com.sun.management.ThreadMXBean;
import java.lang.management.ClassLoadingMXBean;
import java.lang.management.CompilationMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import weft.area.AreaThread;

/**
 * Says why a tick was long: {@code -Dweft.longticks=<ms>} writes some lines to the log for each tick that lasts at least so long. A thread of its own looks every few milliseconds what the server thread and
 * the threads of the areas are doing. For each of them there is its processor time: a thread that has something to do and gets much less of it than the tick is long has lost its core to somebody else.
 * Then there is what else happened in this time: collections, compiled methods, loaded classes, and who else used processors.
 *
 * <p>Without the option nothing runs. With it the ticks cost a little more, and the long ones some milliseconds.</p>
 */
public final class LongTicks {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long LEAST = Math.max(0L, Long.getLong("weft.longticks", 0L)) * 1_000_000L;
    private static final long COMPILER = Long.getLong("weft.longticks.compiler", 0L);
    private static final long LOOK_MILLIS = 3L;
    private static final int FRAMES = 18;
    private static final int STACKS = 3;
    private static final int METHODS = 90;
    private static final int OTHERS = 8;

    /** When the tick began, or 0 between two ticks. Written by the server thread. */
    private static volatile long began;
    /** How long the last one was, and which one. The same. */
    private static volatile long lasted;
    private static volatile int number;
    /** When it was over. The same. */
    private static volatile long ended;

    private LongTicks() {
    }

    /** Server thread. */
    public static void start(final Thread server) {
        if (LEAST == 0L) {
            return;
        }
        final Thread thread = new Thread(() -> run(server), "Weft Long Ticks");
        thread.setDaemon(true);
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
        if (COMPILER != 0L) {
            compiler();
        }
    }

    /** {@code -Dweft.longticks.compiler=<ms>}: also what the compiler works at for so long. While it is at that, everything behind it in the queue runs slowly. */
    private static void compiler() {
        try {
            final jdk.jfr.consumer.RecordingStream stream = new jdk.jfr.consumer.RecordingStream();
            stream.enable("jdk.Compilation").withThreshold(java.time.Duration.ofMillis(COMPILER));
            stream.onEvent("jdk.Compilation", event -> {
                final jdk.jfr.consumer.RecordedMethod method = event.getValue("method");
                LOGGER.info("[weft-longticks] compiler, {}: {} ms until {} for {}.{}, level {}{}, {} bytes of code, {} bytes taken in", event.getThread() == null ? "" : event.getThread().getOSName(),
                    event.getDuration().toMillis(), event.getEndTime(), method.getType().getName(), method.getName(), event.getShort("compileLevel"), event.getBoolean("isOsr") ? " in a loop" : "", event.getLong("codeSize"), event.getLong("inlinedBytes"));
            });
            stream.startAsync();
        } catch (final Throwable thrown) {
            LOGGER.warn("[weft-longticks] The compiler can not be watched", thrown);
        }
    }

    /** Server thread. */
    public static void tick(final boolean starts, final int tick) {
        if (LEAST == 0L) {
            return;
        }
        final long now = System.nanoTime();
        if (starts) {
            number = tick;
            began = now;
        } else {
            lasted = now - began;
            ended = now;
            began = 0L;
        }
    }

    /** What the areas of the tick that goes on have cost, if it is long already. */
    private static volatile String areas = "";

    /** Server thread, when the areas of a tick are done. */
    public static void areas(final java.util.function.Supplier<String> text) {
        if (LEAST != 0L) {
            areas = began != 0L && System.nanoTime() - began > LEAST / 2L ? text.get() : "";
        }
    }

    /** What has come together in the whole process. */
    private static final class Sums {
        private static final ThreadMXBean THREADS = (ThreadMXBean)ManagementFactory.getThreadMXBean();
        private static final CompilationMXBean COMPILER = ManagementFactory.getCompilationMXBean();
        private static final ClassLoadingMXBean CLASSES = ManagementFactory.getClassLoadingMXBean();
        private static final List<GarbageCollectorMXBean> COLLECTORS = ManagementFactory.getGarbageCollectorMXBeans();

        final long[] ids = THREADS.getAllThreadIds();
        final long[] cpu = THREADS.getThreadCpuTime(this.ids);
        final long classes = CLASSES.getTotalLoadedClassCount();
        final long compiled = COMPILER != null && COMPILER.isCompilationTimeMonitoringSupported() ? COMPILER.getTotalCompilationTime() : 0L;
        final long collected = COLLECTORS.stream().mapToLong(bean -> Math.max(0L, bean.getCollectionTime())).sum();

        long of(final long id) {
            for (int i = 0; i < this.ids.length; ++i) {
                if (this.ids[i] == id) {
                    return Math.max(0L, this.cpu[i]);
                }
            }
            return 0L;
        }
    }

    /** The stacks of one thread in the tick that goes on. */
    private static final class Seen {
        final Map<String, int[]> stacks = new HashMap<>();
        /** In how many looks a method was in the stack, wherever. */
        final Map<String, int[]> methods = new HashMap<>();
        int looks;

        void clear() {
            this.stacks.clear();
            this.methods.clear();
            this.looks = 0;
        }
    }

    private static void run(final Thread server) {
        final Map<Thread, Seen> seen = new HashMap<>();
        Sums before = null;
        long tick = 0L;
        long late = 0L;
        final Seen between = new Seen(); // what goes on between two ticks: whoever joins is placed there, and packets and tasks run
        long over = 0L;
        try {
            while (true) {
                final long slept = System.nanoTime();
                Thread.sleep(LOOK_MILLIS);
                final long now = System.nanoTime();
                late = Math.max(late, now - slept - LOOK_MILLIS * 1_000_000L);
                final long began = LongTicks.began;
                if (tick != 0L && began != tick) {
                    if (lasted >= LEAST && !seen.isEmpty()) {
                        describe(server, before, seen, late);
                    }
                    seen.clear();
                    tick = 0L;
                }
                if (began != 0L || ended != over) {
                    if (between.looks * LOOK_MILLIS * 1_000_000L >= LEAST / 3L) {
                        LOGGER.info("[weft-longticks] after tick {}, before the next one, {} looks;{}", number - (began != 0L ? 1 : 0), between.looks, under(between));
                    }
                    between.clear();
                    over = ended;
                }
                if (began == 0L) {
                    if (over != 0L && net.minecraft.server.MinecraftServer.getServer().getPlayerCount() != 0) {
                        look(server, between);
                    }
                    continue;
                }
                if (tick == 0L) {
                    tick = began;
                    before = new Sums();
                    late = 0L;
                }
                if (now - began > LEAST / 8L) {
                    look(server, seen);
                    for (final AreaThread thread : weft.area.Crew.threads()) {
                        look(thread, seen);
                    }
                }
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (final Throwable thrown) {
            LOGGER.error("[weft-longticks] No longer looks for long ticks", thrown);
        }
    }

    private static void look(final Thread thread, final Map<Thread, Seen> all) {
        look(thread, all.computeIfAbsent(thread, unused -> new Seen()));
    }

    private static void look(final Thread thread, final Seen seen) {
        final StackTraceElement[] frames = thread.getStackTrace();
        final StringBuilder text = new StringBuilder();
        int written = 0;
        for (int i = 0; i < frames.length && written < FRAMES; ++i) {
            final String owner = frames[i].getClassName();
            if (owner.startsWith("jdk.internal.") || owner.startsWith("java.lang.invoke.")) {
                continue;
            }
            text.append(written++ == 0 ? "" : " < ").append(owner.substring(owner.lastIndexOf('.') + 1)).append('.').append(frames[i].getMethodName());
        }
        ++seen.looks;
        final java.util.Set<String> methods = new java.util.HashSet<>();
        for (final StackTraceElement frame : frames) {
            methods.add(frame.getClassName().substring(frame.getClassName().lastIndexOf('.') + 1) + "." + frame.getMethodName());
        }
        for (final String method : methods) {
            ++seen.methods.computeIfAbsent(method, unused -> new int[1])[0];
        }
        ++seen.stacks.computeIfAbsent(text.toString(), unused -> new int[1])[0];
    }

    private static void describe(final Thread server, final Sums before, final Map<Thread, Seen> seen, final long late) {
        final double ms = lasted / 1e6;
        final Sums after = new Sums();
        final List<String> lines = new ArrayList<>();
        final StringBuilder areas = new StringBuilder();
        for (final net.minecraft.server.level.ServerLevel level : net.minecraft.server.MinecraftServer.getServer().getAllLevels()) {
            if (level.players().size() != 0) {
                areas.append(String.format(Locale.ROOT, ", %d players in %d areas", level.players().size(), level.weft$areas.all().size()));
            }
        }
        lines.add(String.format(Locale.ROOT, "tick %d lasted %.0f ms%s. In this time: collections %d ms, the compiler %d ms (all of its threads together), %d classes loaded; this thread woke up to %.0f ms too late",
            number, ms, areas, after.collected - before.collected, after.compiled - before.compiled, after.classes - before.classes, late / 1e6));
        if (!LongTicks.areas.isEmpty()) {
            lines.add("  areas" + LongTicks.areas);
        }
        ofThread(server, before, after, seen, lines);
        final Seen main = seen.get(server);
        if (main != null) {
            lines.add(" " + under(main));
        }
        for (final AreaThread thread : weft.area.Crew.threads()) {
            ofThread(thread, before, after, seen, lines);
        }
        final List<long[]> others = new ArrayList<>();
        for (int i = 0; i < after.ids.length; ++i) {
            final long used = after.cpu[i] - before.of(after.ids[i]);
            if (used > 1_000_000L) {
                others.add(new long[] {after.ids[i], used});
            }
        }
        others.sort((a, b) -> Long.compare(b[1], a[1]));
        final StringBuilder line = new StringBuilder("processor time of all threads:");
        for (final long[] other : others.subList(0, Math.min(OTHERS, others.size()))) {
            final ThreadInfo info = Sums.THREADS.getThreadInfo(other[0]);
            line.append(String.format(Locale.ROOT, " %s %.0f ms,", info == null ? "one that has ended" : info.getThreadName(), other[1] / 1e6));
        }
        lines.add(line.append(String.format(Locale.ROOT, " %d more", Math.max(0, others.size() - OTHERS))).toString());
        lines.forEach(text -> LOGGER.info("[weft-longticks] {}", text));
    }

    private static String under(final Seen seen) {
        final StringBuilder under = new StringBuilder(" under these methods, in percent:");
        seen.methods.entrySet().stream().filter(entry -> entry.getValue()[0] * 100 >= 3 * seen.looks).sorted((a, b) -> b.getValue()[0] - a.getValue()[0]).limit(METHODS)
            .forEach(entry -> under.append(' ').append(entry.getKey()).append(' ').append(entry.getValue()[0] * 100 / seen.looks));
        return under.toString();
    }

    private static void ofThread(final Thread thread, final Sums before, final Sums after, final Map<Thread, Seen> all, final List<String> lines) {
        final Seen seen = all.get(thread);
        if (seen == null) {
            return;
        }
        final StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "  %s: %.0f ms of processor time", thread.getName(), (after.of(thread.threadId()) - before.of(thread.threadId())) / 1e6));
        seen.stacks.entrySet().stream().sorted((a, b) -> b.getValue()[0] - a.getValue()[0]).limit(STACKS)
            .forEach(entry -> line.append(String.format(Locale.ROOT, "; %d of %d looks: %s", entry.getValue()[0], seen.looks, entry.getKey())));
        lines.add(line.toString());
    }
}
