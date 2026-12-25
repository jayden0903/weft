package weft.engine;

import com.mojang.logging.LogUtils;
import com.sun.management.HotSpotDiagnosticMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import javax.management.ObjectName;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import weft.Switch;
import weft.net.Packed;

/**
 * Gives memory back to the system while nobody is online.
 *
 * <p>While a server starts, and while a crowd plays, Java makes its heap larger and larger. Afterwards it stays like that: an empty server needs 150 to 250 MB and holds 600 to 1,500,
 * because a collection that would notice comes only when the heap is full again, after many minutes. Here one full collection runs when nobody has been online for a while. It takes some
 * tenths of a second, in which nobody plays, and then Java gives back what the server does not need. When players come the heap grows again as after the start.</p>
 *
 * <p>Nothing happens as long as the heap can not become smaller ({@code -Xms} as large as {@code -Xmx}), as long as the server is busy without players, for example when a plugin makes land,
 * and with another collector than G1.</p>
 */
public final class GiveBack {

    public static final Switch SWITCH = Switch.of("giveback", true);

    private static final Logger LOGGER = LogUtils.getLogger();
    /** Seconds without players, after the start and after the last one has left. By then the land around them is unloaded. */
    private static final int AFTER_START = Integer.getInteger("weft.giveback.start", 30);
    private static final int AFTER_PLAYERS = Integer.getInteger("weft.giveback.empty", 120);
    private static final int LOOK = 10; // seconds
    /** Seconds between two times if nobody has come in between. */
    private static final int AGAIN = 1200;
    /** Percent of the heap that may be empty afterwards. With less room the collector would work all the time, see InitiatingHeapOccupancyPercent. */
    private static final int ROOM = 50;
    private static final long WORTH_IT = 64L << 20;

    private GiveBack() {
    }

    public static void start() {
        if (!SWITCH.enabled()) {
            return;
        }
        final Thread thread = new Thread(GiveBack::run, "Weft Give Back");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    private static void run() {
        try {
            final HotSpotDiagnosticMXBean java = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
            if (java == null || !is(java, "UseG1GC") || heap().getMax() - number(java, "MinHeapSize") < WORTH_IT) {
                return;
            }
            final long least = number(java, "MinHeapSize");
            int wait = AFTER_START;
            boolean came = false;
            long level = 0L; // what the heap was after the last time
            long collections = collections();
            while (true) {
                Thread.sleep(LOOK * 1000L);
                final long now = collections();
                final boolean quiet = now - collections <= 1L;
                collections = now;
                if (MinecraftServer.getServer().getPlayerCount() != 0) {
                    if (level != 0L && !came) {
                        HugePages.again(); // the heap grows in new memory
                    }
                    came = true;
                    wait = AFTER_PLAYERS;
                    level = 0L;
                    continue;
                }
                wait -= LOOK;
                if (wait > 0 || !quiet) {
                    continue;
                }
                came = false;
                wait = AGAIN;
                final long before = heap().getCommitted();
                if (before - Math.max(level, least) < WORTH_IT) {
                    continue;
                }
                Packed.clear();
                final long start = System.nanoTime();
                collect(java);
                final long time = (System.nanoTime() - start) / 1_000_000L;
                trim();
                collections = collections();
                level = heap().getCommitted();
                LOGGER.info("[weft] Nobody is online: the heap went from {} to {} MB in {} ms", before >> 20, level >> 20, time);
            }
        } catch (final InterruptedException ignored) {
            // the server stops
        } catch (final Throwable thrown) { // another Java
            LOGGER.info("[weft] The heap stays as large as it is: {}", thrown.toString());
        }
    }

    /** A full collection, after which the heap is made as large as {@link #ROOM} says. The setting of Java comes back at once, or the heap could not grow with the players. */
    private static void collect(final HotSpotDiagnosticMXBean java) throws Exception {
        final long most = number(java, "MaxHeapFreeRatio");
        final long room = Math.min(most, Math.max(ROOM, number(java, "MinHeapFreeRatio")));
        java.setVMOption("MaxHeapFreeRatio", Long.toString(room));
        try {
            if (is(java, "DisableExplicitGC")) { // meant for plugins that ask for collections while people play. A list of what lives begins with a full collection too
                command("gcClassHistogram", new Object[]{new String[0]}, new String[]{String[].class.getName()});
            } else {
                System.gc();
            }
        } finally {
            java.setVMOption("MaxHeapFreeRatio", Long.toString(most));
        }
    }

    /** What the parts of Java that are written in C have freed, for example the compilers after the start. The library of Linux keeps it otherwise. */
    private static void trim() {
        try {
            command("systemTrimNativeHeap", new Object[0], new String[0]);
        } catch (final Exception ignored) {
            // only on Linux
        }
    }

    private static void command(final String name, final Object[] arguments, final String[] kinds) throws Exception {
        ManagementFactory.getPlatformMBeanServer().invoke(new ObjectName("com.sun.management:type=DiagnosticCommand"), name, arguments, kinds);
    }

    private static MemoryUsage heap() {
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
    }

    private static long collections() {
        long sum = 0L;
        for (final GarbageCollectorMXBean collector : ManagementFactory.getGarbageCollectorMXBeans()) {
            sum += Math.max(0L, collector.getCollectionCount());
        }
        return sum;
    }

    private static boolean is(final HotSpotDiagnosticMXBean java, final String option) {
        return Boolean.parseBoolean(java.getVMOption(option).getValue());
    }

    private static long number(final HotSpotDiagnosticMXBean java, final String option) {
        return Long.parseLong(java.getVMOption(option).getValue());
    }
}
