package weft.net;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.Arrays;

/** Processor time and allocated bytes of all network threads, for {@link weft.AbTest}. */
public final class NetCost {

    private static final ThreadMXBean THREADS = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static long[] ids = {};

    private NetCost() {
    }

    /** Threads begin with the first connections, so look for them now and then. */
    public static void look() {
        final long[] all = THREADS.getAllThreadIds();
        final ThreadInfo[] infos = THREADS.getThreadInfo(all);
        ids = Arrays.stream(infos).filter(info -> info != null && info.getThreadName().startsWith("Netty")).mapToLong(ThreadInfo::getThreadId).toArray();
    }

    /** {@code {nanoseconds, bytes}} since the threads began. */
    public static long[] now() {
        long nanos = 0L;
        long bytes = 0L;
        for (final long id : ids) {
            nanos += Math.max(0L, THREADS.getThreadCpuTime(id));
            bytes += Math.max(0L, THREADS.getThreadAllocatedBytes(id));
        }
        return new long[]{nanos, bytes};
    }
}
