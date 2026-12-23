package weft.engine;

import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import weft.area.AreaThread;
import weft.area.Crew;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The number of loops can be raised for a long run: {@code -Dweft.test.loops=10000000}. */
class WeftEngineTest {

    private static final int LOOPS = Integer.getInteger("weft.test.loops", 200_000);

    @BeforeEach
    void start() {
        Crew.start(4);
    }

    @AfterEach
    void stop() {
        Crew.stop();
    }

    @Test
    void everyItemRunsExactlyOnceAndItsResultIsVisible() {
        final Feature feature = Feature.of("test-once");
        final SplittableRandom random = new SplittableRandom(1L);
        final int[] results = new int[300]; // plain memory: the barrier has to publish it
        for (int loop = 1; loop <= LOOPS; ++loop) {
            final int size = 1 + random.nextInt(results.length);
            final int grain = 1 + random.nextInt(20);
            final int add = loop;
            final boolean ran = WeftEngine.parallelFor(feature, size, grain, (from, to) -> {
                for (int i = from; i < to; ++i) {
                    results[i] += add;
                }
            });
            assertEquals(size > grain, ran);
            for (int i = 0; i < results.length; ++i) {
                if (results[i] != (ran && i < size ? add : 0)) {
                    throw new AssertionError("loop " + loop + " item " + i + " of " + size + ": " + results[i]);
                }
                results[i] = 0;
            }
        }
    }

    @Test
    void onlyTheFirstWorkersTakePartAfterUse() {
        final Feature feature = Feature.of("test-use");
        for (final int count : new int[] {1, 0, 4, 2, 9}) {
            Crew.use(count);
            final int most = Math.min(count, 4);
            assertEquals(most + 1, Crew.parallelism());
            final AtomicIntegerArray runs = new AtomicIntegerArray(4);
            for (int loop = 0; loop < 200; ++loop) {
                assertEquals(most > 0, WeftEngine.parallelFor(feature, 64, 1, (from, to) -> {
                    if (Thread.currentThread() instanceof final AreaThread worker) {
                        runs.incrementAndGet(worker.index);
                    }
                    LockSupport.parkNanos(1_000L); // so that the main thread does not finish alone
                }));
            }
            for (int i = 0; i < 4; ++i) {
                assertEquals(i < most, runs.get(i) > 0, "worker " + i + " of " + count);
            }
        }
    }

    @Test
    void aWorkerThatWakesUpLateNeverRunsAnItemOfALaterLoop() {
        final Feature feature = Feature.of("test-late");
        final AtomicInteger loopNow = new AtomicInteger();
        final AtomicInteger wrong = new AtomicInteger();
        for (int loop = 1; loop <= 3_000; ++loop) {
            final int id = loop;
            loopNow.set(id);
            final AtomicIntegerArray runs = new AtomicIntegerArray(64);
            assertTrue(WeftEngine.parallelFor(feature, 64, 1, (from, to) -> {
                if (loopNow.get() != id) {
                    wrong.incrementAndGet();
                }
                runs.incrementAndGet(from);
                if (Thread.currentThread() instanceof AreaThread && (from & 15) == 0) {
                    LockSupport.parkNanos((from * 37L + id) % 50_000L); // leaves the others behind
                }
            }));
            for (int i = 0; i < 64; ++i) {
                assertEquals(1, runs.get(i));
            }
            if (loop % 100 == 0) {
                LockSupport.parkNanos(1_000_000L); // lets the workers fall asleep
            }
        }
        assertEquals(0, wrong.get());
    }

    @Test
    void anExceptionEndsTheLoopAndTurnsTheFeatureOff() {
        final Feature feature = Feature.of("test-failure");
        final Feature other = Feature.of("test-other");
        assertFalse(WeftEngine.parallelFor(feature, 1_000, 1, (from, to) -> {
            if (from == 500) {
                throw new IllegalStateException("expected by the test");
            }
        }));
        assertTrue(feature.isTripped());
        assertFalse(WeftEngine.parallelFor(feature, 1_000, 1, (from, to) -> {
        }));
        assertTrue(WeftEngine.parallelFor(other, 1_000, 1, (from, to) -> {
        }));
    }

    @Test
    void aLoopInsideALoopAndALoopFromAnotherThreadAreRefused() throws InterruptedException {
        final Feature feature = Feature.of("test-nested");
        final AtomicInteger nested = new AtomicInteger();
        final RangeTask nothing = (from, to) -> {
        };
        assertTrue(WeftEngine.parallelFor(feature, 100, 1, (from, to) -> {
            if (WeftEngine.parallelFor(feature, 100, 1, nothing)) {
                nested.incrementAndGet();
            }
        }));
        assertEquals(0, nested.get());
        final boolean[] ran = new boolean[1];
        final Thread stranger = new Thread(() -> ran[0] = WeftEngine.parallelFor(feature, 100, 1, nothing));
        stranger.start();
        stranger.join();
        assertFalse(ran[0]);
    }

    @Test
    void stoppedWorkersEnd() throws InterruptedException {
        LockSupport.parkNanos(5_000_000L);
        Crew.stop();
        final Thread[] threads = new Thread[Thread.activeCount() + 16];
        final int count = Thread.enumerate(threads);
        for (int i = 0; i < count; ++i) {
            if (threads[i] instanceof AreaThread) {
                threads[i].join(2_000L);
                assertFalse(threads[i].isAlive());
            }
        }
        assertFalse(WeftEngine.parallelFor(Feature.of("test-stopped"), 100, 1, (from, to) -> {
        }));
    }
}
