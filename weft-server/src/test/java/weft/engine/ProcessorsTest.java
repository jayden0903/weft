package weft.engine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ProcessorsTest {

    @TempDir
    Path root;

    private void write(final String file, final String text) throws IOException {
        Files.createDirectories(this.root.resolve(file).getParent());
        Files.writeString(this.root.resolve(file), text);
    }

    @Test
    void theSmallestLimitAroundTheServerCounts() throws IOException {
        this.write("a/cpu.max", "400000 100000\n");
        this.write("a/b/cpu.max", "max 100000\n");
        this.write("a/b/c/cpu.max", "600000 100000\n");
        this.write("a/cpu.stat", "usage_usec 5\nnr_throttled 3\nthrottled_usec 1234\n");
        final Processors.Limit limit = Processors.limit(this.root, List.of("0::/a/b/c"));
        assertEquals(4.0, limit.processors());
        assertEquals(1_234_000L, Processors.stopped(limit.statistics()));
        assertNull(Processors.limit(this.root, List.of("0::/other")));
    }

    @Test
    void inAContainerTheGroupIsTheRoot() throws IOException {
        this.write("cpu.max", "250000 100000\n");
        assertEquals(2.5, Processors.limit(this.root, List.of("0::/")).processors());
        assertEquals(2.5, Processors.limit(this.root, List.of("0::/../other")).processors());
        assertEquals(0L, Processors.stopped(this.root.resolve("cpu.stat")));
    }

    @Test
    void theFirstVersionOfTheGroups() throws IOException {
        this.write("cpu/docker/x/cpu.cfs_quota_us", "300000\n");
        this.write("cpu/docker/x/cpu.cfs_period_us", "100000\n");
        this.write("cpu/docker/x/cpu.stat", "nr_periods 9\nthrottled_time 77\n");
        this.write("cpu/cpu.cfs_quota_us", "-1\n");
        this.write("cpu/cpu.cfs_period_us", "100000\n");
        final Processors.Limit limit = Processors.limit(this.root, List.of("5:memory:/docker/x", "4:cpu,cpuacct:/docker/x"));
        assertEquals(3.0, limit.processors());
        assertEquals(77L, Processors.stopped(limit.statistics()));
    }

    @Test
    void wholeProcessorsCount() {
        assertEquals(8, Processors.count(8, Double.POSITIVE_INFINITY));
        assertEquals(2, Processors.count(8, 2.5));
        assertEquals(4, Processors.count(8, 3.9));
        assertEquals(4, Processors.count(4, 6.0));
        assertEquals(1, Processors.count(8, 0.3));
    }
}
