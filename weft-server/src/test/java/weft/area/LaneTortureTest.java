package weft.area;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.Arrays;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import weft.lane.Lane;
import weft.lane.LaneStats;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Areas made by hand, with turns that do everything the lane has: calls, calls that reach others, loans, calls and further loans inside of a loan, whole levels at rest, teleports of items from one to
 * the other. The same rounds with 0 threads and with many have to give the same log for every area, and no item may be lost or doubled. Everything is plain memory.
 *
 * <p>{@code -Dweft.test.seconds=120} for the long one.</p>
 */
class LaneTortureTest {

    private static final int SECONDS = Integer.getInteger("weft.test.seconds", 5);
    private static final int THREADS = Integer.getInteger("weft.test.threads", 7);
    private static final int AREAS = 12;
    private static final int TICKS = 40;
    private static final int TURNS = 150;
    private static final int ITEMS = 1_000;

    private static final class Land {
        final Area area;
        /** Items, wherever they are. Written by everybody, always with this area at rest or by its own turn. */
        long items = ITEMS;
        /** Who writes here right now. */
        Object writer;
        /** What its own turns and their listeners have done, in order. */
        long log;
        /** Visits from others. */
        long visits;

        Land(final int id) {
            this.area = new Area(null, id, false);
        }

        void write(final Object who, final long change) {
            assertTrue(this.writer == null || this.writer == who, "two write at once");
            final Object before = this.writer;
            this.writer = who;
            this.items += change;
            ++this.visits;
            this.writer = before;
        }

        void log(final long what) {
            this.log = (this.log ^ what) * 0x9E3779B97F4A7C15L;
        }
    }

    private static final class Round {
        final Land[] lands = new Land[AREAS];
        final long seed;
        long calls; // main only
        long events; // main only

        Round(final long seed) {
            this.seed = seed;
            Arrays.setAll(this.lands, Land::new);
        }

        /** One tick of one area, by whoever has it. */
        void area(final Here here, final int id, final int tick) {
            final Land land = this.lands[id];
            final SplittableRandom random = new SplittableRandom(this.seed * 31L + tick * 1_000L + id);
            here.enter(land.area);
            try {
                for (int turn = 0; turn < TURNS; ++turn) {
                    Lane.between(here);
                    assertTrue(land.writer == null, "a turn begins and somebody writes here");
                    final Object me = land; // the turns of this area
                    land.writer = me;
                    final int what = random.nextInt(100);
                    final Land other = this.lands[random.nextInt(AREAS)];
                    final Land third = this.lands[random.nextInt(AREAS)];
                    land.log(what);
                    if (what < 60) {
                        spin(random.nextInt(2_000));
                    } else if (what < 80) { // an event
                        this.call(here, land, me, () -> this.event(land, turn(tick, id), null));
                    } else if (what < 88) { // whose listener moves items
                        this.call(here, land, me, () -> this.event(land, turn(tick, id), () -> this.move(other, third)));
                    } else if (what < 94) { // nobody has thought of this place
                        this.touch(here, land, me, other);
                        this.move(land, other, me);
                        if (what < 92) {
                            this.call(here, land, me, () -> this.event(land, turn(tick, id), () -> this.move(land, third)));
                        }
                        if (what < 91) {
                            this.touch(here, land, me, third);
                            this.move(land, third, me);
                        }
                        spin(random.nextInt(2_000));
                    } else if (what < 98) { // a statistic of somebody far away
                        this.call(here, land, me, () -> {
                            Lane.reach(other.area);
                            other.write(land, 0L);
                        });
                    } else { // a list of everybody
                        this.call(here, land, me, () -> {
                            long sum = 0L;
                            for (final Land one : this.lands) {
                                Lane.reach(one.area);
                            }
                            for (final Land one : this.lands) {
                                sum += one.items;
                            }
                            assertEquals((long)AREAS * ITEMS, sum, "an item is between two places");
                        });
                    }
                    land.writer = null;
                }
            } finally {
                here.leave();
            }
        }

        private static long turn(final int tick, final int id) {
            return tick * 100L + id;
        }

        private void touch(final Here here, final Land land, final Object me, final Land other) {
            land.writer = null; // main may write while the turn stands there
            Lane.touches(here, other.area, "a place");
            assertTrue(land.writer == null);
            land.writer = me;
        }

        private void call(final Here here, final Land land, final Object me, final Runnable task) {
            land.writer = null;
            Lane.call(here, () -> {
                assertTrue(!Here.now().ofAreaThread && Here.now().area == land.area);
                ++this.calls;
                task.run();
            });
            assertTrue(land.writer == null, "somebody still writes after a call");
            land.writer = me;
        }

        private void event(final Land land, final long what, final Runnable listener) {
            ++this.events;
            land.log(what);
            if (listener != null) {
                listener.run();
            }
        }

        private void move(final Land from, final Land to) {
            Lane.reach(from.area);
            Lane.reach(to.area);
            from.write(this, -3L);
            spin(300);
            to.write(this, 3L);
        }

        /** By a turn that has borrowed the other one. */
        private void move(final Land from, final Land to, final Object me) {
            from.items -= 5L;
            if (to == from) {
                to.items += 5L;
            } else {
                to.write(me, 5L);
            }
        }

        void run(final int threads) {
            final Here main = Here.now();
            for (int tick = 0; tick < TICKS; ++tick) {
                final int now = tick;
                Areas.begin(true);
                final AtomicInteger next = new AtomicInteger();
                final AtomicInteger left = new AtomicInteger(AREAS);
                final AtomicReference<Throwable> thrown = new AtomicReference<>();
                if (threads != 0) {
                    Crew.publish(new Work() {
                        @Override
                        protected void work() {
                            final Here here = Here.now();
                            while (Crew.mayGoOn((AreaThread)Thread.currentThread())) {
                                final int id = next.getAndIncrement();
                                if (id >= AREAS) {
                                    break;
                                }
                                try {
                                    Round.this.area(here, id, now);
                                } catch (final Throwable failure) {
                                    thrown.compareAndSet(null, failure);
                                }
                                if (left.decrementAndGet() == 0) {
                                    Lane.wakeMain();
                                }
                            }
                        }
                    }, threads);
                }
                // main takes areas as well in every other tick, and always if it is alone
                for (int id; (threads == 0 || (now & 1) == 0) && (id = next.getAndIncrement()) < AREAS; ) {
                    this.area(main, id, now);
                    left.decrementAndGet();
                    Lane.over();
                }
                Lane.serveUntil(() -> left.get() == 0);
                if (threads != 0) {
                    Crew.withdraw();
                }
                Areas.end();
                if (thrown.get() != null) {
                    throw new AssertionError("tick " + now, thrown.get());
                }
                assertEquals((long)AREAS * ITEMS, Arrays.stream(this.lands).mapToLong(land -> land.items).sum(), "items");
            }
        }

        long[] logs() {
            return Arrays.stream(this.lands).mapToLong(land -> land.log).toArray();
        }
    }

    private static void spin(final int nanos) {
        final long start = System.nanoTime();
        while (System.nanoTime() - start < nanos) {
            Thread.onSpinWait();
        }
    }

    @Test
    void theSameWithManyThreads() throws InterruptedException {
        assumeTrue(Areas.ENABLED, "needs -Dweft.areas=true");
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final int[] rounds = new int[1];
        final long[] calls = new long[1];
        final Thread main = new TickThread(() -> {
            Crew.start(THREADS);
            final long end = System.nanoTime() + SECONDS * 1_000_000_000L;
            for (long seed = 1L; System.nanoTime() < end; ++seed) {
                final Round many = new Round(seed);
                many.run(THREADS);
                final Round alone = new Round(seed);
                alone.run(0);
                assertArrayEquals(alone.logs(), many.logs(), "logs of the areas");
                assertEquals(alone.calls, many.calls);
                assertEquals(alone.events, many.events);
                ++rounds[0];
                calls[0] += many.calls;
            }
            Crew.stop();
        }, "test main");
        main.setUncaughtExceptionHandler((thread, thrown) -> failure.set(thrown));
        main.start();
        long seen = -1L;
        while (main.isAlive()) {
            main.join(20_000L);
            if (main.isAlive() && rounds[0] == seen) {
                final StringBuilder where = new StringBuilder("it hangs");
                Thread.getAllStackTraces().forEach((thread, stack) -> {
                    if (thread instanceof TickThread) {
                        where.append('\n').append(thread).append('\n').append(String.join("\n  ", Arrays.stream(stack).limit(12).map(Object::toString).toList()));
                    }
                });
                throw new AssertionError(where);
            }
            seen = rounds[0];
        }
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
        System.out.println("rounds of " + TICKS + " ticks: " + rounds[0] + ", calls with " + THREADS + " threads: " + calls[0]);
        LaneStats.describe().forEach(System.out::println);
    }
}
