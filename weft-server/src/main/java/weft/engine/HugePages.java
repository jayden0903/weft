package weft.engine;

import com.mojang.logging.LogUtils;
import com.sun.jna.Function;
import com.sun.jna.Pointer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import weft.Switch;

/**
 * Large memory pages for what the tick reads and runs, on Linux.
 *
 * <p>A tick jumps through a gigabyte of objects and some megabytes of code. With pages of 4 KB the processor has to look up the address again and again, on a
 * virtual machine in two tables behind each other. With pages of 2 MB it hardly has to. Java does that itself with {@code -XX:+UseTransparentHugePages}, but only
 * for the heap and the code, and only if somebody adds the option. Here the server asks the kernel for it, for its own memory only. Nothing of the
 * system is changed, and nothing happens where the administrator has switched large pages off ({@code never}).</p>
 *
 * <p>The contents of the memory and all results stay the same. A thread of its own does it after the start, and looks again later, because the
 * memory for code and classes grows.</p>
 */
public final class HugePages {

    public static final Switch SWITCH = Switch.of("hugepages", true);

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Path SETTING = Path.of("/sys/kernel/mm/transparent_hugepage/enabled");
    private static final Path MAPS = Path.of("/proc/self/smaps");

    private static final long PAGE = 2L << 20;
    private static final long LARGE = 512L << 20; // only the heap is that large
    private static final int MADV_HUGEPAGE = 14; // whatever is touched from now on
    private static final int MADV_COLLAPSE = 25; // what is there already, since Linux 6.1. Before, the kernel's own thread does it slowly
    private static final int[] PAUSES = {0, 60, 120, 300, 600}; // seconds, then the last one again and again

    private HugePages() {
    }

    /** One private piece of memory without a file. */
    private record Piece(long from, long to, boolean code, long resident, long huge) {

        long first() {
            return this.from + PAGE - 1 & -PAGE;
        }

        long last() {
            return this.to & -PAGE;
        }

        /** Code, heap, or something that is in memory anyway. Everything else would grow. */
        boolean isWorthIt() {
            return this.last() > this.first() && this.huge < (this.last() - this.first()) / 10 * 9
                && (this.code || this.to - this.from >= LARGE || this.resident >= (this.to - this.from) / 10 * 9);
        }
    }

    public static void start() {
        if (!SWITCH.enabled() || !System.getProperty("os.name").equals("Linux")) {
            return;
        }
        final Thread thread = new Thread(HugePages::run, "Weft Huge Pages");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    private static void run() {
        try {
            if (Files.readString(SETTING).contains("[never]")) {
                return;
            }
            final Function madvise = Function.getFunction("c", "madvise");
            final Map<Long, Long> done = new HashMap<>(); // up to where the piece that begins here has been handled
            for (int round = 0; ; ++round) {
                Thread.sleep(PAUSES[Math.min(round, PAUSES.length - 1)] * 1000L);
                final long start = System.nanoTime();
                long asked = 0L;
                long made = 0L;
                for (final Piece piece : pieces()) {
                    if (!piece.isWorthIt() || done.getOrDefault(piece.from, 0L) >= piece.last()) {
                        continue;
                    }
                    done.put(piece.from, piece.last());
                    madvise.invokeInt(new Object[]{new Pointer(piece.first()), piece.last() - piece.first(), MADV_HUGEPAGE});
                    for (long at = piece.first(); at < piece.last(); at += PAGE) { // one by one: other threads that need new memory wait meanwhile
                        asked += PAGE;
                        if (madvise.invokeInt(new Object[]{new Pointer(at), PAGE, MADV_COLLAPSE}) == 0) {
                            made += PAGE;
                        }
                    }
                }
                if (asked != 0L) {
                    LOGGER.info("[weft] Large memory pages for {} of {} MB in {} ms", made >> 20, asked >> 20, (System.nanoTime() - start) / 1_000_000L);
                }
            }
        } catch (final InterruptedException ignored) {
            // the server stops
        } catch (final Throwable thrown) { // no JNA, no such call, another kernel: then the pages stay small
            LOGGER.info("[weft] No large memory pages: {}", thrown.toString());
        }
    }

    /** What the kernel says about the memory of this process. */
    private static List<Piece> pieces() throws IOException {
        final List<Piece> pieces = new ArrayList<>();
        long from = 0L;
        long to = 0L;
        boolean fits = false;
        boolean code = false;
        long resident = 0L;
        for (final String line : Files.readAllLines(MAPS)) {
            final int colon = line.indexOf(':');
            final int space = line.indexOf(' ');
            if (space > 0 && (colon < 0 || colon > space)) { // "7f0000000000-7f0000200000 rw-p 00000000 00:00 0"
                final String[] parts = line.trim().split("\\s+");
                final int dash = parts[0].indexOf('-');
                from = Long.parseUnsignedLong(parts[0].substring(0, dash), 16);
                to = Long.parseUnsignedLong(parts[0].substring(dash + 1), 16);
                code = parts[1].equals("rwxp");
                fits = parts.length == 5 && parts[4].equals("0") && (code || parts[1].equals("rw-p")); // no name, no file
            } else if (fits && line.startsWith("Rss:")) {
                resident = kilobytes(line);
            } else if (fits && line.startsWith("AnonHugePages:")) {
                pieces.add(new Piece(from, to, code, resident, kilobytes(line)));
            }
        }
        return pieces;
    }

    private static long kilobytes(final String line) {
        final String[] parts = line.split("\\s+");
        return Long.parseLong(parts[1]) << 10;
    }
}
