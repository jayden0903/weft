package weft.worldgen;

import com.sun.jna.Memory;
import com.sun.jna.NativeLibrary;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.locks.LockSupport;
import weft.Switch;

/**
 * More generation threads than Paper would start, which rest while a tick runs. Between two ticks every processor may generate; during a tick only as many threads as there are
 * real cores left beside the main thread, because two threads on the halves of one core slow each other down, and no priority changes that. A thread rests after a
 * chunk's noise, when it holds nothing that others wait for, and not longer than one tick should take.
 */
public final class GiveWay {

    public static final Switch SWITCH = Switch.of("gen.giveway", true);
    /** The number of threads if the owner has not set one. */
    public static final Switch THREADS = Switch.of("gen.threads", true);

    private static final long LONGEST = 50_000_000L;
    private static final int CORES = cores();
    private static final int IN_TICK = Math.max(1, CORES - 1);
    private static final java.util.concurrent.atomic.AtomicInteger RESTED = new java.util.concurrent.atomic.AtomicInteger();

    private static volatile boolean ticking;
    private static final Set<Thread> RESTING = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private GiveWay() {
    }

    /** What Paper would take, or more on machines where it takes one or two. */
    public static int threads(final int paper) {
        if (!THREADS.enabled()) {
            return paper;
        }
        final int processors = Runtime.getRuntime().availableProcessors();
        return Math.max(paper, processors <= 8 ? Math.max(1, processors - 1) : Math.max(7, processors / 2));
    }

    /** Main thread. */
    public static void tick(final boolean starts) {
        if (!starts) {
            wake();
        } else if (SWITCH.on()) {
            ticking = true;
        }
    }

    /** Main thread, before it waits for a chunk in the middle of a tick. Returns what {@link #waited} needs. */
    public static boolean waits() {
        final boolean before = ticking;
        if (before) {
            wake();
        }
        return before;
    }

    public static void waited(final boolean before) {
        if (before) {
            ticking = true;
        }
    }

    private static void wake() {
        ticking = false;
        for (final Thread thread : RESTING) {
            LockSupport.unpark(thread);
        }
    }

    /** A generation thread between two chunks, holding nothing. */
    static void rest() {
        if (!ticking) {
            return;
        }
        // as many as are more than the cores beside the tick; counted, because the names of the threads change when their number is set again
        final int most = ca.spottedleaf.moonrise.common.util.MoonriseCommon.WORKER_POOL.getCoreThreads().length - IN_TICK;
        if (most <= 0) {
            return;
        }
        if (RESTED.incrementAndGet() > most) {
            RESTED.decrementAndGet();
            return;
        }
        final Thread self = Thread.currentThread();
        final long until = System.nanoTime() + LONGEST;
        RESTING.add(self);
        try {
            long left;
            while (ticking && (left = until - System.nanoTime()) > 0L) {
                LockSupport.parkNanos("giving way to the tick", left);
            }
        } finally {
            RESTING.remove(self);
            RESTED.decrementAndGet();
        }
    }

    /** Real cores this process may use: half of what the system calls processors where a core counts twice. */
    private static int cores() {
        final int processors = Runtime.getRuntime().availableProcessors();
        final Integer own = Integer.getInteger("weft.gen.cores");
        if (own != null) {
            return own;
        }
        final String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        try {
            if (os.contains("linux")) {
                String allowed = null;
                for (final String line : Files.readAllLines(Path.of("/proc/self/status"))) {
                    if (line.startsWith("Cpus_allowed_list:")) {
                        allowed = line.substring(line.indexOf(':') + 1).trim();
                    }
                }
                final Set<String> found = new HashSet<>();
                for (final String part : allowed.split(",")) {
                    final String[] ends = part.split("-");
                    for (int i = Integer.parseInt(ends[0]); i <= Integer.parseInt(ends[ends.length - 1]); ++i) {
                        found.add(Files.readString(Path.of("/sys/devices/system/cpu/cpu" + i + "/topology/thread_siblings_list")).trim());
                    }
                }
                return Math.min(processors, found.size()); // a container may allow fewer processors than it shows
            }
            if (os.contains("mac")) {
                final Memory value = new Memory(4);
                final Memory size = new Memory(8);
                size.setLong(0, 4L);
                if (NativeLibrary.getProcess().getFunction("sysctlbyname").invokeInt(new Object[] {"hw.physicalcpu", value, size, null, 0L}) == 0) {
                    return Math.min(processors, value.getInt(0));
                }
            }
        } catch (final Throwable ignored) {
            // guess
        }
        return System.getProperty("os.arch").contains("64") && !System.getProperty("os.arch").contains("aarch") ? Math.max(1, processors / 2) : processors;
    }

    public static String describe() {
        return CORES + " real cores, " + IN_TICK + " generation threads during a tick";
    }
}
