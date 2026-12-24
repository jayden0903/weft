package weft;

import com.mojang.logging.LogUtils;
import com.sun.management.OperatingSystemMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.Arrays;
import java.util.Locale;
import java.util.SplittableRandom;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import weft.area.Crew;

/**
 * How the tick time depends on the number of threads: {@code -Dweft.scale=0,1,3,7} runs one block of ticks with each number of
 * workers, all inside one running server. It counts for everything that uses the {@link Crew}.
 * With 0 workers the serial code runs.
 *
 * <p>A round has one block of every number, in a random order. The next round has the opposite order, so whatever grows steadily
 * while the test runs adds the same to every number, and each follows every other one as often as the other way round. The seed
 * is {@code weft.scale.seed}. A block covers every position of the 20-tick cycle once.</p>
 *
 * <p>Results go to the log, one line per block with every single tick, in microseconds. The CPU time counts from the first measured
 * tick to the start of the next block, with what happens between the ticks; that of the whole machine shows whether other programs
 * took cores away. {@code scripts/scale.py} evaluates the lines.</p>
 */
public final class ScaleTest {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int SKIPPED = 2;
    private static final int TICKS = 20;
    /** {@code -Dweft.scale.align=50}: every tick begins when the clock of the machine has a multiple of so many milliseconds, so that several servers tick at the same time. */
    private static final int ALIGN = Integer.getInteger("weft.scale.align", 0);

    private static final int[] WORKERS = Arrays.stream(System.getProperty("weft.scale", "0").split(",")).mapToInt(text -> Integer.parseInt(text.trim())).distinct().toArray();
    /** So many workers have to be started. */
    public static final int MOST = Arrays.stream(WORKERS).max().orElse(0);

    private static final SplittableRandom ORDER = new SplittableRandom(Long.getLong("weft.scale.seed", 20261223L));
    private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
    private static final OperatingSystemMXBean SYSTEM = (OperatingSystemMXBean)ManagementFactory.getOperatingSystemMXBean();

    private static final int[] round = WORKERS.clone();
    private static final long[][] nanos = new long[TICKS][Timings.PHASES.length];
    private static int rounds;
    private static int place;
    private static int tick;
    // at the first measured tick
    private static long wall;
    private static long cpuMain;
    private static long cpuWorkers;
    private static long cpuAll;
    private static long collected;

    static {
        if (Weft.AB) {
            throw new IllegalArgumentException("Use either weft.ab or weft.scale");
        }
    }

    private ScaleTest() {
    }

    static void startTick() {
        while (ALIGN != 0 && System.currentTimeMillis() % ALIGN > 1L) {
            java.util.concurrent.locks.LockSupport.parkNanos(200_000L);
        }
        if (tick == SKIPPED + TICKS) {
            report();
            tick = 0;
            if (++place == round.length) {
                place = 0;
                ++rounds;
            }
        }
        if (tick == 0) {
            if (place == 0) {
                nextRound();
            }
            Crew.use(round[place]);
        } else if (tick == SKIPPED) {
            collected = collectedMillis();
            cpuMain = THREADS.getCurrentThreadCpuTime();
            cpuWorkers = Crew.cpuNanos(THREADS);
            cpuAll = SYSTEM.getProcessCpuTime();
            SYSTEM.getCpuLoad(); // the next call gives the load since this one
            Counts.clear();
            wall = System.nanoTime();
        }
    }

    static void endTick(final long[] phases) {
        if (tick >= SKIPPED) {
            System.arraycopy(phases, 0, nanos[tick - SKIPPED], 0, phases.length);
        }
        ++tick;
    }

    private static void nextRound() {
        if (Boolean.getBoolean("weft.lane.callers") && rounds % 10 == 0) {
            weft.lane.LaneStats.describe().forEach(LOGGER::info);
        }
        final int[] last = round.clone();
        for (int i = round.length - 1; i >= 0; --i) {
            if ((rounds & 1) == 1) {
                round[i] = last[last.length - 1 - i];
            } else {
                final int other = ORDER.nextInt(i + 1);
                final int workers = round[i];
                round[i] = round[other];
                round[other] = workers;
            }
        }
    }

    private static void report() {
        final long time = System.nanoTime() - wall;
        final long all = SYSTEM.getProcessCpuTime() - cpuAll;
        final double load = SYSTEM.getCpuLoad();
        final long workers = Crew.cpuNanos(THREADS) - cpuWorkers;
        final long main = THREADS.getCurrentThreadCpuTime() - cpuMain;
        final StringBuilder out = new StringBuilder(4096).append("{\"time\":").append(System.currentTimeMillis()).append(",\"round\":").append(rounds).append(",\"place\":").append(place).append(",\"workers\":").append(round[place])
            .append(",\"players\":").append(MinecraftServer.getServer().getPlayerCount())
            .append(",\"wall\":").append(perTick(time)).append(",\"cpu_main\":").append(perTick(main)).append(",\"cpu_workers\":").append(perTick(workers))
            .append(",\"cpu_process\":").append(perTick(all)).append(",\"cpu_machine\":").append(perTick((long)(Math.max(0.0, load) * SYSTEM.getAvailableProcessors() * time)))
            .append(",\"gc_ms\":").append(collectedMillis() - collected);
        if (Counts.ON) {
            Counts.write(out);
        }
        out.append(",\"us\":{");
        boolean first = true;
        for (final Timings.Phase phase : Timings.PHASES) {
            final int index = phase.ordinal();
            if (Arrays.stream(nanos).allMatch(values -> values[index] == 0L)) {
                continue;
            }
            out.append(first ? "\"" : ",\"").append(phase.name().toLowerCase(Locale.ROOT)).append("\":[");
            first = false;
            for (int i = 0; i < TICKS; ++i) {
                out.append(i == 0 ? "" : ",").append(Math.round(nanos[i][index] / 1000.0));
            }
            out.append(']');
        }
        LOGGER.info("[weft-scale] {}", out.append("}}"));
    }

    /** In microseconds. */
    private static long perTick(final long nanos) {
        return nanos / (TICKS * 1000L);
    }

    private static long collectedMillis() {
        long sum = 0L;
        for (final GarbageCollectorMXBean collector : ManagementFactory.getGarbageCollectorMXBeans()) {
            sum += collector.getCollectionTime();
        }
        return sum;
    }
}
