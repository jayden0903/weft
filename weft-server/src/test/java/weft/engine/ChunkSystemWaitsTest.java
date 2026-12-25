package weft.engine;

import ca.spottedleaf.concurrentutil.executor.thread.PrioritisedThreadPool;
import ca.spottedleaf.concurrentutil.lock.ReentrantAreaLock;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The two classes of the library that Weft has its own copies of, because they sleep for microseconds, which Windows does not know. */
class ChunkSystemWaitsTest {

    private static final int THREADS = 6;
    private static final int SIDE = 5;
    private static final int SHIFT = 4;

    @Test
    void oneAtATimeInEachSection() throws InterruptedException {
        final ReentrantAreaLock lock = new ReentrantAreaLock(SHIFT);
        final long[] counts = new long[SIDE * SIDE]; // plain memory
        final long[] expected = new long[THREADS];
        final AtomicReference<Throwable> thrown = new AtomicReference<>();
        final Thread[] threads = new Thread[THREADS];
        for (int i = 0; i < THREADS; ++i) {
            final int own = i;
            threads[i] = new Thread(() -> {
                try {
                    final SplittableRandom random = new SplittableRandom(own);
                    for (int round = 0; round < 60_000; ++round) {
                        final int x = random.nextInt(SIDE);
                        final int z = random.nextInt(SIDE);
                        final int toX = Math.min(SIDE - 1, x + random.nextInt(3));
                        final int toZ = Math.min(SIDE - 1, z + random.nextInt(3));
                        final ReentrantAreaLock.Node node = lock.lock(x << SHIFT, z << SHIFT, toX << SHIFT, toZ << SHIFT);
                        final ReentrantAreaLock.Node inner = lock.lock(x << SHIFT, z << SHIFT); // it has that already
                        for (int atZ = z; atZ <= toZ; ++atZ) {
                            for (int atX = x; atX <= toX; ++atX) {
                                ++counts[atX + atZ * SIDE];
                                ++expected[own];
                            }
                        }
                        lock.unlock(inner);
                        lock.unlock(node);
                    }
                } catch (final Throwable failure) {
                    thrown.compareAndSet(null, failure);
                }
            }, "lock test " + i);
            threads[i].setDaemon(true);
        }
        for (final Thread thread : threads) {
            thread.start();
        }
        for (final Thread thread : threads) {
            thread.join(60_000L);
            assertTrue(!thread.isAlive(), "it hangs");
        }
        assertNull(thrown.get(), () -> thrown.get().toString());
        assertEquals(java.util.Arrays.stream(expected).sum(), java.util.Arrays.stream(counts).sum());
    }

    /** One task at a time, and each one queues the next when the threads may be about to sleep. */
    @Test
    void noTaskIsForgotten() throws InterruptedException {
        final PrioritisedThreadPool pool = new PrioritisedThreadPool(thread -> thread.setDaemon(true));
        pool.adjustThreadCount(3);
        final PrioritisedThreadPool.ExecutorGroup group = pool.createExecutorGroup(0, 0);
        final PrioritisedThreadPool.ExecutorGroup.ThreadPoolExecutor[] steps = {group.createExecutor(2, 1_000_000L, 0), group.createExecutor(1, 1_000_000L, 0)};
        final int tasks = 20_000;
        final CountDownLatch done = new CountDownLatch(tasks);
        final SplittableRandom random = new SplittableRandom(5L);
        final Runnable[] task = new Runnable[1];
        task[0] = () -> {
            done.countDown();
            final long left = done.getCount();
            if (left != 0L) {
                if (random.nextInt(8) == 0) {
                    for (int i = random.nextInt(3_000); i > 0; --i) {
                        Thread.onSpinWait();
                    }
                }
                steps[(int)(left & 1L)].queueTask(task[0]);
            }
        };
        steps[0].queueTask(task[0]);
        final boolean all = done.await(60L, TimeUnit.SECONDS);
        pool.shutdown(false);
        assertTrue(all, done.getCount() + " tasks are left");
    }
}
