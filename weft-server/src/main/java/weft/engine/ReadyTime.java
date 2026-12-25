package weft.engine;

import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * How long a thread has stood ready without getting a processor, as the scheduler of Linux counts it. Waiting for a lock, for the disk or for the garbage collector is not in it. Two
 * readings of a file that is no file, some microseconds each.
 */
public final class ReadyTime {

    private final RandomAccessFile file; // a channel would be closed for good if a plugin interrupts the server thread
    private final byte[] buffer = new byte[128];

    private ReadyTime(final RandomAccessFile file) {
        this.file = file;
    }

    /** @return for the calling thread, or null if the system does not say it */
    public static ReadyTime ofThisThread() {
        if (!System.getProperty("os.name").equals("Linux")) {
            return null;
        }
        try {
            final ReadyTime time = new ReadyTime(new RandomAccessFile("/proc/" + Files.readSymbolicLink(Path.of("/proc/thread-self")) + "/schedstat", "r"));
            return time.nanos() > 0L ? time : null; // 0: the kernel does not count
        } catch (final Exception e) {
            return null;
        }
    }

    /** @return nanoseconds since the thread began, or -1. Only one thread may ask */
    public long nanos() {
        try {
            this.file.seek(0L);
            final int length = this.file.read(this.buffer);
            this.turns = number(this.buffer, length, 2);
            return number(this.buffer, length, 1);
        } catch (final Exception e) {
            return -1L;
        }
    }

    private long turns;

    /** @return how many times the thread had got a processor when {@link #nanos} was asked */
    public long turns() {
        return this.turns;
    }

    /** One of the numbers in the line: 0 is the time on a processor, 1 the time ready without one, 2 the number of turns. */
    static long number(final byte[] line, final int length, final int index) {
        int i = 0;
        for (int skipped = 0; skipped < index; ++skipped, ++i) {
            while (i < length && line[i] != ' ') {
                ++i;
            }
        }
        long value = -1L;
        for (; i < length && line[i] >= '0' && line[i] <= '9'; ++i) {
            value = Math.max(value, 0L) * 10L + line[i] - '0';
        }
        return value;
    }
}
