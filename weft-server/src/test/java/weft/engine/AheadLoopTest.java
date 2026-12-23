package weft.engine;

import java.util.SplittableRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import weft.area.AreaThread;
import weft.area.Crew;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AheadLoopTest {

    private static final int LOOPS = Integer.getInteger("weft.test.loops", 20_000);

    @BeforeEach
    void start() {
        Crew.start(4);
    }

    @AfterEach
    void stop() {
        Crew.release();
        Crew.stop();
    }

    /** All cells of the world have the same value, except while the main thread writes. All of this is plain memory. */
    private static final class Reader extends AheadLoop {

        final long[] world = new long[64];
        final long[] seen = new long[200];
        volatile int torn;
        int failAt = -1;
        int endAt = -1;

        Reader(final Feature feature) {
            super(feature);
        }

        @Override
        protected void run(final int item, final int slot) {
            if (item == this.failAt) {
                throw new IllegalStateException("expected by the test");
            }
            for (int step = 0; step < 4; ++step) {
                if (!this.mayGoOn(slot)) {
                    return;
                }
                final long first = this.world[0];
                for (final long cell : this.world) {
                    if (cell != first) {
                        this.torn = 1;
                    }
                }
                this.seen[item] = first;
            }
            if (item % 7 == this.endAt) {
                this.expectEndAt(item);
            }
        }

        void write() {
            this.pause();
            for (int i = 0; i < this.world.length; ++i) {
                ++this.world[i];
            }
        }
    }

    @Test
    void theWorldStandsStillWhileItIsRead() {
        final Reader reader = new Reader(Feature.of("test-ahead"));
        final SplittableRandom random = new SplittableRandom(1L);
        for (int loop = 0; loop < LOOPS; ++loop) {
            final int size = 1 + random.nextInt(reader.seen.length);
            final long before = reader.world[0];
            if (random.nextInt(4) == 0) {
                Crew.hold();
            }
            reader.endAt = random.nextInt(-3, 7);
            assertTrue(reader.start(size));
            final int last = random.nextInt(3) == 0 ? random.nextInt(size) : size;
            for (int item = 0; item < last; ++item) {
                assertTrue(reader.await(item));
                if (reader.seen[item] < before || reader.seen[item] > reader.world[0]) {
                    throw new AssertionError("item " + item + " saw " + reader.seen[item]);
                }
                if (random.nextInt(8) == 0) {
                    reader.write();
                    if (random.nextBoolean()) {
                        reader.write();
                    }
                    if (random.nextBoolean()) {
                        reader.resume();
                    }
                }
            }
            reader.end();
            for (int i = 0; i < reader.world.length; ++i) {
                ++reader.world[i]; // nobody reads any more
            }
            if (random.nextInt(4) == 0) {
                Crew.release();
            }
        }
        assertEquals(0, reader.torn);
    }

    @Test
    void anExceptionEndsTheLoopAndTurnsTheFeatureOff() {
        final Feature feature = Feature.of("test-ahead-failure");
        final Reader reader = new Reader(feature);
        reader.failAt = 50;
        assertTrue(reader.start(100));
        int item = 0;
        while (reader.await(item)) {
            ++item;
        }
        assertTrue(item <= 50);
        reader.end();
        assertTrue(feature.isTripped());
        assertFalse(reader.start(100));
    }

    @Test
    void onlyOneLoopRuns() {
        final Feature feature = Feature.of("test-ahead-nested");
        final Reader reader = new Reader(feature);
        final Reader other = new Reader(feature);
        assertTrue(reader.start(100));
        assertFalse(other.start(100));
        assertFalse(WeftEngine.parallelFor(feature, 100, 1, (from, to) -> {
        }));
        reader.end();
        assertTrue(other.start(100));
        other.end();
        Crew.stop();
        assertFalse(reader.start(100));
    }

    @Test
    void workersThatAreKeptAwakeEndToo() throws InterruptedException {
        Thread.sleep(20L); // until they sleep
        Crew.hold();
        Thread.sleep(20L); // until they are awake
        Crew.stop();
        for (final Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread instanceof AreaThread) {
                thread.join(5000L);
                assertFalse(thread.isAlive());
            }
        }
    }
}
