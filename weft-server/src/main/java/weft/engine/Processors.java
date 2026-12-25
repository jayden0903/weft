package weft.engine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * How many processors the server really has. Java counts those of the machine, and in most containers what the container was given. It does not when somebody has told it a number, and Java 21 looks at one
 * group of processes only: a limit of a group around it stays unseen. So the limits are read here as well, on Linux.
 */
public final class Processors {

    private static final Path GROUPS = Path.of("/sys/fs/cgroup");
    /** Where the limit is that counts, or null. */
    private static final Limit LIMIT = System.getProperty("os.name", "").equals("Linux") ? limit(GROUPS, ofThisProcess()) : null;
    /** At least 1. Of a limit of 2.5 processors the half one is not counted: threads that need it would be stopped with all others. */
    public static final int COUNT = count(Runtime.getRuntime().availableProcessors(), LIMIT == null ? Double.POSITIVE_INFINITY : LIMIT.processors);

    /**
     * @param processors as many as the group may use
     * @param statistics the file that says for how long it was stopped
     */
    record Limit(double processors, Path statistics) {
    }

    private Processors() {
    }

    static int count(final int java, final double limit) {
        return Math.max(1, (int)Math.min(java, limit + 0.25));
    }

    public static boolean isLimited() {
        return LIMIT != null;
    }

    /** @return for how many nanoseconds the processes of the group have been stopped so far because they had used up their part, or 0 if there is no limit. Reads a file, some 20 microseconds */
    public static long stoppedNanos() {
        return LIMIT == null ? 0L : stopped(LIMIT.statistics);
    }

    static long stopped(final Path statistics) {
        try {
            for (final String line : Files.readAllLines(statistics)) {
                if (line.startsWith("throttled_usec ")) {
                    return Long.parseLong(line.substring(15).trim()) * 1_000L;
                } else if (line.startsWith("throttled_time ")) { // the first version of the groups counts in nanoseconds
                    return Long.parseLong(line.substring(15).trim());
                }
            }
        } catch (final IOException | RuntimeException e) {
            // it is not known then
        }
        return 0L;
    }

    private static List<String> ofThisProcess() {
        try {
            return Files.readAllLines(Path.of("/proc/self/cgroup"));
        } catch (final IOException | RuntimeException e) {
            return List.of();
        }
    }

    /**
     * The smallest limit of the group and of those around it.
     *
     * @param lines of the form {@code 0::/a/b}, or {@code 4:cpu,cpuacct:/a/b} in the first version. In a container the path is often one that only the machine outside knows: then the group is the root
     */
    static Limit limit(final Path root, final List<String> lines) {
        Limit least = null;
        for (final String line : lines) {
            final String[] parts = line.split(":", 3);
            if (parts.length != 3) {
                continue;
            }
            final boolean old = List.of(parts[1].split(",")).contains("cpu");
            if (!old && !parts[1].isEmpty()) {
                continue;
            }
            for (final Path base : old ? List.of(root.resolve(parts[1]), root.resolve("cpu")) : List.of(root)) {
                for (final Path group : withParents(base, parts[2])) {
                    final double processors = old ? quotient(read(group.resolve("cpu.cfs_quota_us")), read(group.resolve("cpu.cfs_period_us"))) : quotient(read(group.resolve("cpu.max")));
                    if (processors > 0.0 && (least == null || processors < least.processors)) {
                        least = new Limit(processors, group.resolve("cpu.stat"));
                    }
                }
            }
        }
        return least;
    }

    private static List<Path> withParents(final Path base, final String path) {
        final List<Path> groups = new ArrayList<>();
        groups.add(base);
        Path group = base;
        for (final String name : path.split("/")) {
            if (name.equals("..")) {
                return groups; // a process outside of its container's groups
            } else if (!name.isEmpty()) {
                group = group.resolve(name);
                groups.add(group);
            }
        }
        return groups;
    }

    private static double quotient(final String line) {
        final String[] parts = line.trim().split("\\s+");
        return parts.length == 2 ? quotient(parts[0], parts[1]) : 0.0;
    }

    /** 0 if there is no limit: {@code max}, or -1 in the first version. */
    private static double quotient(final String quota, final String period) {
        try {
            final long nanos = Long.parseLong(quota.trim());
            final long of = Long.parseLong(period.trim());
            return nanos > 0L && of > 0L ? (double)nanos / of : 0.0;
        } catch (final NumberFormatException e) {
            return 0.0;
        }
    }

    private static String read(final Path file) {
        try {
            return Files.isReadable(file) ? Files.readString(file) : "";
        } catch (final IOException | RuntimeException e) {
            return "";
        }
    }
}
