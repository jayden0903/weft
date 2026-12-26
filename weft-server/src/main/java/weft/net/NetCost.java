package weft.net;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.Arrays;

/** Processor time and allocated bytes of all network threads, and the processor time of Weft's own threads and of the whole server, for {@link weft.AbTest}. */
public final class NetCost {

    private static final ThreadMXBean THREADS = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final com.sun.management.OperatingSystemMXBean SYSTEM = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    private static long[] ids = {};
    private static long[] helpers = {};

    private NetCost() {
    }

    /** Threads begin with the first connections, so look for them now and then. */
    public static void look() {
        final long[] all = THREADS.getAllThreadIds();
        final ThreadInfo[] infos = THREADS.getThreadInfo(all);
        ids = named(infos, "Netty");
        helpers = named(infos, "Weft ");
    }

    private static long[] named(final ThreadInfo[] infos, final String start) {
        return Arrays.stream(infos).filter(info -> info != null && info.getThreadName().startsWith(start)).mapToLong(ThreadInfo::getThreadId).toArray();
    }

    /** {@code {nanoseconds, bytes}} of the network threads since they began, and the nanoseconds of the helpers and of all threads. */
    public static long[] now() {
        long nanos = 0L;
        long bytes = 0L;
        for (final long id : ids) {
            nanos += Math.max(0L, THREADS.getThreadCpuTime(id));
            bytes += Math.max(0L, THREADS.getThreadAllocatedBytes(id));
        }
        long helped = 0L;
        for (final long id : helpers) {
            helped += Math.max(0L, THREADS.getThreadCpuTime(id));
        }
        return new long[]{nanos, bytes, helped, SYSTEM.getProcessCpuTime()};
    }
}
