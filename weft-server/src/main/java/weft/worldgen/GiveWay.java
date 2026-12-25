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
 * step or after loading one, when it holds nothing that others wait for, and not longer than one tick should take ({@link #LONGER} if it is one more than that).
 *
 * <p>If the server thread does not get its processor nevertheless (the compiler, the network and the garbage collector want one too, and rented processors are often halves without saying so), more of them
 * rest, all but one if need be: see {@link #ends}.</p>
 */
public final class GiveWay {

    public static final Switch SWITCH = Switch.of("gen.giveway", true);
    /** The number of threads if the owner has not set one. */
    public static final Switch THREADS = Switch.of("gen.threads", true);

    private static final long LONGEST = 50_000_000L;
    /** For those that rest because the server thread is short of processor time. Its ticks take longer than they should then, and would lose their second half to threads that come back. */
    private static final long LONGER = 120_000_000L;
    private static final int CORES = cores();
    private static final int IN_TICK = Math.max(1, CORES - 1);
    /** More threads rest while the server thread is short of processor time. */
    private static final Switch SHORT = Switch.of("gen.giveway.short", true);
    /** On Linux the system says how long the server thread stood ready without a processor. Elsewhere everything counts that was not processor time, pauses of the garbage collector too. */
    private static final Switch EXACT = Switch.of("gen.giveway.exact", true);
    /** A tick below this length is no reason. */
    private static final long LONG_TICK = 25_000_000L;
    /** Windows counts the processor time of a thread in whole clock interrupts of 15.6 ms, so a difference of two readings may be too small by one of them. */
    private static final long GRAIN = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("windows") ? 16_000_000L : 0L;
    private static final java.lang.management.ThreadMXBean TIMES = java.lang.management.ManagementFactory.getThreadMXBean();
    private static final boolean HAS_TIMES = TIMES.isCurrentThreadCpuTimeSupported() && TIMES.isThreadCpuTimeEnabled();
    private static final java.util.concurrent.atomic.AtomicInteger RESTED = new java.util.concurrent.atomic.AtomicInteger();

    /** How many threads of the tick wait for the chunk system. */
    private static final java.util.concurrent.atomic.AtomicInteger HURRY = new java.util.concurrent.atomic.AtomicInteger();

    private static volatile boolean ticking;
    /** How many more threads rest. */
    private static volatile int more;
    // server thread
    private static float shortage;
    private static weft.engine.ReadyTime ready;
    private static boolean asked;
    private static long startReady;
    private static long startWall;
    private static long startOwn;
    private static long waitedFor;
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
            ends();
        } else if (SWITCH.on()) {
            if (HAS_TIMES && SHORT.on()) {
                if (!asked) {
                    asked = true;
                    ready = EXACT.enabled() ? weft.engine.ReadyTime.ofThisThread() : null;
                }
                startReady = ready == null ? 0L : ready.nanos();
                waitedFor = 0L;
                startOwn = TIMES.getCurrentThreadCpuTime();
                startWall = System.nanoTime();
            }
            ticking = true;
        }
    }

    /**
     * A long tick in which the server thread had to wait for a processor an eighth of the time, or, where nobody says that, did not run for a quarter of it, although it had nothing to wait
     * for. A single one counts only for the next tick; ten good ones make up for one bad one.
     */
    private static void ends() {
        if (startWall == 0L) {
            return;
        }
        final long wall = System.nanoTime() - startWall - waitedFor;
        startWall = 0L;
        if (ready != null ? isShort(wall, ready.nanos() - startReady) : isShort(wall, TIMES.getCurrentThreadCpuTime() - startOwn, GRAIN)) {
            shortage = Math.min(shortage + 1.0F, ca.spottedleaf.moonrise.common.util.MoonriseCommon.WORKER_POOL.getCoreThreads().length);
        } else if (shortage > 0.0F) {
            shortage = Math.max(0.0F, shortage - 0.1F);
        } else {
            return;
        }
        more = (int) shortage;
    }

    static boolean isShort(final long wall, final long ready) {
        return wall >= LONG_TICK && ready > wall / 8L;
    }

    static boolean isShort(final long wall, final long own, final long grain) {
        return wall >= LONG_TICK && wall - own - grain > wall / 4L;
    }

    /** Main thread, before it waits for a chunk in the middle of a tick. Returns what {@link #waited} needs. */
    public static boolean waits() {
        final boolean before = ticking;
        if (before) {
            wake();
            waitedFor -= System.nanoTime();
        }
        return before;
    }

    public static void waited(final boolean before) {
        if (before) {
            waitedFor += System.nanoTime();
            ticking = true;
        }
    }

    /** Server thread: it has waited so long for others in its tick. That is no lack of a processor. */
    public static void waitedFor(final long nanos) {
        if (ticking) { // else this wait lies in one between waits and waited, which counts it already
            waitedFor += nanos;
        }
    }

    /** Any thread of the tick, before it waits for something that generation threads do, until {@link #calm}: nobody rests meanwhile. Returns what that needs. */
    public static long hurry() {
        HURRY.incrementAndGet();
        unpark();
        return System.nanoTime();
    }

    /** If it is the server thread, the time since then is no lack of a processor either. */
    public static void calm(final long since) {
        HURRY.decrementAndGet();
        if (weft.area.Here.onServerThread()) {
            waitedFor(System.nanoTime() - since);
        }
    }

    private static void wake() {
        ticking = false;
        unpark();
    }

    private static void unpark() {
        for (final Thread thread : RESTING) {
            LockSupport.unpark(thread);
        }
    }

    /** A generation thread between two chunks, holding nothing. Never the server thread itself: it would wait for its own tick to end, until the time is up. */
    public static void rest() {
        if (!ticking || HURRY.get() != 0 || ca.spottedleaf.moonrise.common.util.TickThread.isTickThread()) {
            return;
        }
        // as many as are more than the cores beside the tick; counted, because the names of the threads change when their number is set again
        final int threads = ca.spottedleaf.moonrise.common.util.MoonriseCommon.WORKER_POOL.getCoreThreads().length;
        final int most = Math.min(threads - 1, Math.max(0, threads - IN_TICK) + more);
        if (most <= 0) {
            return;
        }
        if (RESTED.incrementAndGet() > most) {
            RESTED.decrementAndGet();
            return;
        }
        final Thread self = Thread.currentThread();
        final long until = System.nanoTime() + (RESTED.get() > Math.max(0, threads - IN_TICK) ? LONGER : LONGEST);
        RESTING.add(self);
        try {
            long left;
            while (ticking && HURRY.get() == 0 && (left = until - System.nanoTime()) > 0L) {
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
