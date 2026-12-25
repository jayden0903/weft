package weft.engine;

import com.mojang.logging.LogUtils;
import com.sun.jna.Function;
import com.sun.jna.Pointer;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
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
 * <p>Only memory that is in use already becomes large, looked at in blocks of 2 MB. A block that was never touched would otherwise be filled with zeros, and a
 * server that nobody plays on would hold its whole heap in memory.</p>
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
    private static final int MADV_HUGEPAGE = 14; // whatever is touched from now on
    private static final int MADV_COLLAPSE = 25; // what is there already, since Linux 6.1. Before, the kernel's own thread does it slowly
    private static final int[] PAUSES = {0, 60, 120, 300, 600}; // seconds, then the last one again and again

    private static boolean again;

    private HugePages() {
    }

    /** The heap was given back and grows again: looks a minute from now, and then as after the start. */
    static synchronized void again() {
        again = true;
        HugePages.class.notifyAll();
    }

    /** One private piece of memory without a file. */
    private record Piece(long from, long to, long resident, long huge) {

        long first() {
            return this.from + PAGE - 1 & -PAGE;
        }

        long last() {
            return this.to & -PAGE;
        }

        /** Has it a whole block that is in memory and not large yet? */
        boolean isWorthIt() {
            return this.last() > this.first() && this.huge < (this.last() - this.first()) / 10 * 9 && this.resident - this.huge >= PAGE / 10 * 9;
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
            final Function mincore = Function.getFunction("c", "mincore");
            final int small = Function.getFunction("c", "getpagesize").invokeInt(new Object[0]);
            final LongOpenHashSet done = new LongOpenHashSet(); // blocks that have been handled and are still in memory
            for (int round = 0; ; ++round) {
                synchronized (HugePages.class) {
                    final long until = System.nanoTime() + PAUSES[Math.min(round, PAUSES.length - 1)] * 1_000_000_000L;
                    for (long left; !again && (left = until - System.nanoTime()) > 0L; ) {
                        HugePages.class.wait(left / 1_000_000L + 1L);
                    }
                    if (again) { // what was handled may have been given back and be new memory now
                        again = false;
                        done.clear();
                        round = 0;
                        continue;
                    }
                }
                final long start = System.nanoTime();
                long asked = 0L;
                long made = 0L;
                for (final Piece piece : pieces()) {
                    if (!piece.isWorthIt()) {
                        continue;
                    }
                    final byte[] present = new byte[(int) ((piece.last() - piece.first()) / small)];
                    if (mincore.invokeInt(new Object[]{new Pointer(piece.first()), piece.last() - piece.first(), present}) != 0) {
                        continue; // given back in the meantime
                    }
                    for (long at = piece.first(); at < piece.last(); at += PAGE) { // one by one: other threads that need new memory wait meanwhile
                        if (!isInUse(present, (int) ((at - piece.first()) / small), (int) (PAGE / small))) {
                            done.remove(at);
                            continue;
                        }
                        if (!done.add(at)) {
                            continue;
                        }
                        asked += PAGE;
                        madvise.invokeInt(new Object[]{new Pointer(at), PAGE, MADV_HUGEPAGE});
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

    /** Nine tenths of the block are in memory, so it hardly grows if it becomes one large page. */
    static boolean isInUse(final byte[] present, final int from, final int count) {
        int found = 0;
        for (int index = from; index < from + count; ++index) {
            found += present[index] & 1;
        }
        return found * 10 >= count * 9;
    }

    /** What the kernel says about the memory of this process. */
    private static List<Piece> pieces() throws IOException {
        final List<Piece> pieces = new ArrayList<>();
        long from = 0L;
        long to = 0L;
        boolean fits = false;
        long resident = 0L;
        for (final String line : Files.readAllLines(MAPS)) {
            final int colon = line.indexOf(':');
            final int space = line.indexOf(' ');
            if (space > 0 && (colon < 0 || colon > space)) { // "7f0000000000-7f0000200000 rw-p 00000000 00:00 0"
                final String[] parts = line.trim().split("\\s+");
                final int dash = parts[0].indexOf('-');
                from = Long.parseUnsignedLong(parts[0].substring(0, dash), 16);
                to = Long.parseUnsignedLong(parts[0].substring(dash + 1), 16);
                fits = parts.length == 5 && parts[4].equals("0") && (parts[1].equals("rwxp") || parts[1].equals("rw-p")); // code or data, no name, no file
            } else if (fits && line.startsWith("Rss:")) {
                resident = kilobytes(line);
            } else if (fits && line.startsWith("AnonHugePages:")) {
                pieces.add(new Piece(from, to, resident, kilobytes(line)));
            }
        }
        return pieces;
    }

    private static long kilobytes(final String line) {
        final String[] parts = line.split("\\s+");
        return Long.parseLong(parts[1]) << 10;
    }
}
