package weft;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.LongBuffer;
import java.util.Locale;
import weft.area.Crew;
import weft.area.Here;

/**
 * Why the same work takes longer on many threads: {@code -Dweft.counts=<counts.dylib>} (see {@code scripts/counts/counts.c}, macOS only) reads the instructions, cycles and the
 * processor time of a thread at each border between two parts of an area's tick, for the fast and for the slow cores. More instructions are work that was added, more cycles per
 * instruction are caches, memory and lines that several threads write, fewer cycles per second are the clock, and time that is not processor time is waiting.
 * {@link ScaleTest} writes the sums to its lines, {@code scripts/price.py} evaluates them. A reading costs 0.15 us.
 */
public final class Counts {

    private static final String LIBRARY = System.getProperty("weft.counts");
    public static final boolean ON = LIBRARY != null;
    private static final boolean FAST = Boolean.getBoolean("weft.counts.fast");
    /** Per kind of core: instructions, cycles, time in user mode and in the kernel, that is {@link #READ}. Then the clock on the wall, the time that the thread has waited for the main thread (code of plugins), and how often. */
    private static final int FIELDS = 11;
    public static final int READ = 8;
    private static final Of[] ALL = new Of[ON ? Crew.THREADS + Crew.SPARES + 1 : 0];

    static {
        if (ON) {
            System.load(LIBRARY);
            for (int i = 0; i < ALL.length; ++i) {
                ALL[i] = new Of();
            }
        }
    }

    private Counts() {
    }

    private static native long address(ByteBuffer buffer);

    private static native int read(long address);

    private static native int prefer();

    /** {@code -Dweft.counts.fast=true}: the calling thread asks for the fast cores. */
    public static void preferFastCores() {
        if (ON && FAST) {
            prefer();
        }
    }

    /** What one thread has counted. */
    private static final class Of {
        private final LongBuffer now;
        private final long address;
        private long[] last = new long[FIELDS];
        private long[] next = new long[FIELDS];
        private final long[] sums = new long[Timings.PHASES.length * FIELDS + 32];

        Of() {
            final ByteBuffer buffer = ByteBuffer.allocateDirect(256).order(ByteOrder.nativeOrder());
            this.now = buffer.asLongBuffer();
            this.address = Counts.address(buffer);
        }

        void look() {
            Counts.read(this.address);
            this.now.get(0, this.next, 0, READ);
            this.next[READ] = System.nanoTime();
            final Here here = Here.now();
            this.next[READ + 1] = here.waited;
            this.next[READ + 2] = here.calls;
        }
    }

    /** What the calling thread has counted so far, {@link #READ} numbers. */
    public static void look(final long[] into) {
        final Of own = own();
        Counts.read(own.address);
        own.now.get(0, into, 0, READ);
    }

    private static Of own() {
        return ALL[Crew.slot()];
    }

    /** The thread begins with an area. */
    public static void begin() {
        if (ON) {
            final Of own = own();
            own.look();
            final long[] last = own.last;
            own.last = own.next;
            own.next = last;
        }
    }

    /** All since the last call belongs to this phase. */
    public static void mark(final Timings.Phase phase) {
        if (ON) {
            final Of own = own();
            own.look();
            final int at = phase.ordinal() * FIELDS;
            for (int i = 0; i < FIELDS; ++i) {
                own.sums[at + i] += own.next[i] - own.last[i];
            }
            final long[] last = own.last;
            own.last = own.next;
            own.next = last;
        }
    }

    /** Main thread, while no area runs. */
    static void clear() {
        for (final Of of : ALL) {
            java.util.Arrays.fill(of.sums, 0L);
        }
    }

    /** The sums of all threads. Main thread, while no area runs. */
    static void write(final StringBuilder out) {
        out.append(",\"counts\":{");
        boolean first = true;
        for (final Timings.Phase phase : Timings.PHASES) {
            final long[] sum = new long[FIELDS];
            for (final Of of : ALL) {
                for (int i = 0; i < FIELDS; ++i) {
                    sum[i] += of.sums[phase.ordinal() * FIELDS + i];
                }
            }
            if (sum[READ] != 0L) {
                out.append(first ? "\"" : ",\"").append(phase.name().toLowerCase(Locale.ROOT)).append("\":").append(java.util.Arrays.toString(sum).replace(" ", ""));
                first = false;
            }
        }
        out.append('}');
    }
}
