package weft.area;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import weft.lane.Lane;
import weft.lane.Locks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Handing the turn to the main thread and back, and bringing areas to rest. Everything that is written is plain memory: a missing fence or a second writer loses counts. */
class LaneTest {

    private static final int TURNS = Integer.getInteger("weft.test.turns", 300_000);
    private static final int AREAS = 3;

    private static void onMain(final Runnable test) throws InterruptedException {
        assumeTrue(Areas.ENABLED, "needs -Dweft.areas=true");
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread main = new TickThread(test, "test main");
        main.setUncaughtExceptionHandler((thread, thrown) -> failure.set(thrown));
        main.start();
        main.join(120_000L);
        assertTrue(!main.isAlive(), "it hangs");
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
    }

    /** What belongs to an area. */
    private static final class Land {
        long value;
        boolean inTurn;
        long expected; // written by whoever adds to value, in its own way: the sum of all of them is known at the end
    }

    @Test
    void nobodyWritesAtTheSameTime() throws InterruptedException {
        onMain(() -> {
            Crew.start(AREAS);
            Areas.begin(true);
            final Area[] areas = new Area[AREAS];
            final Land[] lands = new Land[AREAS];
            for (int i = 0; i < AREAS; ++i) {
                areas[i] = new Area(null, i, false);
                lands[i] = new Land();
            }
            final long[] ofServer = new long[1]; // only the main thread may write it
            final long[] byTurns = new long[AREAS];
            final long[] byCalls = new long[AREAS];
            final AtomicInteger left = new AtomicInteger(AREAS);
            final AtomicReference<Throwable> thrown = new AtomicReference<>();
            Crew.publish(new Work() {
                @Override
                protected void work() {
                    final Here here = Here.now();
                    final int own = Crew.slot() - 1;
                    if (own >= AREAS) {
                        return; // a spare thread
                    }
                    final SplittableRandom random = new SplittableRandom(own);
                    here.enter(areas[own]);
                    try {
                        for (int turn = 0; turn < TURNS; ++turn) {
                            Lane.between(here);
                            lands[own].inTurn = true;
                            ++lands[own].value;
                            ++byTurns[own];
                            if (random.nextInt(50) == 0) {
                                final int other = random.nextInt(AREAS);
                                lands[own].inTurn = false; // at a call a listener may write here
                                Lane.call(here, () -> {
                                    assertSame(areas[own], Here.now().area);
                                    assertSame(here.turn, Here.now().turn);
                                    ++ofServer[0];
                                    Lane.reach(areas[other]);
                                    assertTrue(!lands[other].inTurn);
                                    ++lands[other].value;
                                    ++lands[own].value;
                                });
                                byCalls[own] += 2L;
                                lands[own].inTurn = true;
                            }
                            lands[own].inTurn = false;
                        }
                    } catch (final Throwable failure) {
                        thrown.compareAndSet(null, failure);
                    } finally {
                        here.leave();
                        left.decrementAndGet();
                    }
                }
            }, AREAS);
            final SplittableRandom random = new SplittableRandom(99L);
            long byMain = 0L;
            while (left.get() != 0) {
                Lane.serve();
                if (random.nextInt(4) == 0) {
                    final int other = random.nextInt(AREAS);
                    Lane.reach(areas[other]);
                    assertTrue(!lands[other].inTurn);
                    ++lands[other].value;
                    ++byMain;
                    Lane.over();
                }
            }
            Crew.withdraw();
            Areas.end();
            Crew.stop();
            assertNull(thrown.get(), () -> thrown.get().toString());
            long sum = 0L;
            long expected = byMain;
            long calls = 0L;
            for (int i = 0; i < AREAS; ++i) {
                sum += lands[i].value;
                expected += byTurns[i] + byCalls[i];
                calls += byCalls[i] / 2L;
            }
            assertEquals(expected, sum);
            assertEquals(calls, ofServer[0]);
            assertTrue(calls > 0L && byMain > 0L);
        });
    }

    /** A flag that means "a call inside of a call" is a thread: it stops the listener that this thread waits for, but not another area that comes to the same place. */
    @Test
    void whatAThreadHasBegunGoesOnInItsCallOnly() throws InterruptedException {
        onMain(() -> {
            Crew.start(2);
            Areas.begin(true);
            final Area[] areas = {new Area(null, 0, false), new Area(null, 1, false)};
            final AtomicReference<Throwable> thrown = new AtomicReference<>();
            final AtomicReference<Thread> begun = new AtomicReference<>();
            final AtomicInteger left = new AtomicInteger(2);
            final Thread main = Thread.currentThread();
            Crew.publish(new Work() {
                @Override
                protected void work() {
                    final Here here = Here.now();
                    final int own = Crew.slot() - 1;
                    if (own > 1) {
                        return; // a spare thread
                    }
                    here.enter(areas[own]);
                    try {
                        if (own == 0) {
                            begun.set(here.thread);
                            assertTrue(Lane.isInside(here.thread));
                            Lane.call(here, () -> {
                                assertTrue(Lane.isInside(here.thread) && Lane.isInside(main));
                                Lane.reach(areas[1]);
                                assertTrue(Lane.isInside(here.thread));
                            });
                            assertTrue(!Lane.isInside(main));
                        } else {
                            while (begun.get() == null) {
                                Thread.onSpinWait();
                            }
                            for (int i = 0; i < 1000; ++i) {
                                Lane.between(here);
                                assertTrue(!Lane.isInside(begun.get()));
                            }
                            Lane.call(here, () -> assertTrue(!Lane.isInside(begun.get())));
                        }
                    } catch (final Throwable failure) {
                        thrown.compareAndSet(null, failure);
                    } finally {
                        here.leave();
                        left.decrementAndGet();
                    }
                }
            }, 2);
            while (left.get() != 0) {
                Lane.serve();
            }
            assertTrue(!Lane.isInside(begun.get()) && !Lane.isInside(null));
            Crew.withdraw();
            Areas.end();
            Crew.stop();
            assertNull(thrown.get(), () -> thrown.get().toString());
        });
    }

    /** When the main thread hangs in a listener, those that are kept awake have to go to sleep, and later work still has to reach them. */
    @Test
    void heldThreadsSleepWhenNothingComes() throws InterruptedException {
        onMain(() -> {
            Crew.start(3);
            for (int round = 0; round < 50; ++round) {
                Crew.hold();
                final long start = System.nanoTime();
                boolean asleep = false;
                while (round % 10 == 0 && !asleep && System.nanoTime() - start < 5_000_000_000L) {
                    LockSupport.parkNanos(1_000_000L);
                    asleep = true;
                    for (final AreaThread thread : Crew.threads()) {
                        asleep &= thread.getState() == Thread.State.WAITING;
                    }
                }
                assertTrue(asleep || round % 10 != 0, "they stay awake");
                final AtomicInteger came = new AtomicInteger();
                Crew.publish(new Work() {
                    @Override
                    protected void work() {
                        came.incrementAndGet();
                    }
                }, 3);
                while (came.get() < 3) {
                    assertTrue(System.nanoTime() - start < 20_000_000_000L, "the work reaches only " + came.get());
                    Thread.onSpinWait();
                }
                Crew.withdraw();
                Crew.release();
            }
            Crew.stop();
        });
    }

    @Test
    void whatIsHeldBeginsWhenTheMainThreadLetsGo() throws InterruptedException {
        onMain(() -> {
            Crew.start(2);
            for (int round = 0; round < 300; ++round) {
                Areas.begin(true);
                final Area[] areas = {new Area(null, 0, false), new Area(null, 1, false)};
                final long[] turns = new long[2]; // plain memory, read while the area rests
                final boolean[] free = new boolean[1];
                final AtomicInteger left = new AtomicInteger(2);
                final AtomicReference<Throwable> thrown = new AtomicReference<>();
                Lane.reach(areas[0]);
                Lane.hold();
                Crew.publish(new Work() {
                    @Override
                    protected void work() {
                        final Here here = Here.now();
                        final int own = Crew.slot() - 1;
                        if (own >= 2) {
                            return; // a spare thread
                        }
                        here.enter(areas[own]);
                        try {
                            for (int turn = 0; turn < 2_000; ++turn) {
                                Lane.between(here);
                                assertTrue(own == 1 || free[0], "it runs although it is held");
                                ++turns[own];
                            }
                        } catch (final Throwable failure) {
                            thrown.compareAndSet(null, failure);
                        } finally {
                            here.leave();
                            left.decrementAndGet();
                        }
                    }
                }, 2);
                for (int i = 0; i < 20; ++i) { // lane turns of its own, which let go of what they have reached themselves
                    Lane.own(() -> {
                        Lane.reach(areas[1]);
                        Lane.reach(areas[0]);
                        ++turns[1];
                        ++turns[0];
                    });
                    assertTrue(!areas[1].isWanted() && areas[0].isWanted());
                }
                free[0] = true;
                Lane.letGo();
                Lane.serveUntil(() -> left.get() == 0);
                Crew.withdraw();
                Areas.end();
                assertNull(thrown.get(), () -> thrown.get().toString());
                assertEquals(2_020L, turns[0]);
                assertEquals(2_020L, turns[1]);
            }
            Crew.stop();
        });
    }

    @Test
    void whatACallThrowsArrivesAndLocksAreNoticed() throws InterruptedException {
        onMain(() -> {
            Crew.start(1);
            Areas.begin(true);
            final Area area = new Area(null, 0, false);
            final AtomicReference<Throwable> thrown = new AtomicReference<>();
            final AtomicInteger left = new AtomicInteger(1);
            Crew.publish(new Work() {
                @Override
                protected void work() {
                    final Here here = Here.now();
                    if (Crew.slot() != 1) {
                        return; // a spare thread, awake because the first one waits for the main thread
                    }
                    try {
                        assertTrue(!TickThread.isTickThread(), "without an area it is no tick thread");
                        here.enter(area);
                        assertTrue(TickThread.isTickThread());
                        assertEquals("from a listener", assertThrows(IllegalArgumentException.class, () -> Lane.call(here, () -> {
                            throw new IllegalArgumentException("from a listener");
                        })).getMessage());
                        Locks.taken();
                        assertThrows(IllegalStateException.class, () -> Lane.call(here, () -> {}));
                        Locks.released();
                        Lane.call(here, () -> {});
                        assertThrows(IllegalStateException.class, () -> Lane.reach(new Area(null, 1, false)));
                        here.leave();
                    } catch (final Throwable failure) {
                        thrown.set(failure);
                    } finally {
                        left.decrementAndGet();
                    }
                }
            }, 1);
            while (left.get() != 0) {
                Lane.serve();
            }
            Crew.withdraw();
            Areas.end();
            Crew.stop();
            assertNull(thrown.get(), () -> thrown.get().toString());
        });
    }

    @Test
    void anAreaThreadCanNotRunWhileTheGatesSleep() throws InterruptedException {
        onMain(() -> {
            Crew.start(1);
            Areas.begin(false);
            final AtomicReference<Throwable> thrown = new AtomicReference<>();
            final AtomicInteger left = new AtomicInteger(1);
            Crew.publish(new Work() {
                @Override
                protected void work() {
                    if (Crew.slot() != 1) {
                        return; // a spare thread
                    }
                    try {
                        assertThrows(IllegalStateException.class, () -> Here.now().enter(new Area(null, 0, false)));
                        assertNull(Here.now().area);
                    } catch (final Throwable failure) {
                        thrown.set(failure);
                    } finally {
                        left.decrementAndGet();
                    }
                }
            }, 1);
            while (left.get() != 0) {
                Thread.onSpinWait();
            }
            Crew.withdraw();
            Areas.end();
            Crew.stop();
            assertNull(thrown.get(), () -> thrown.get().toString());
        });
    }

    @Test
    void aJoinedAreaIsTheOther() throws InterruptedException {
        onMain(() -> {
            final Area a = new Area(null, 0, false);
            final Area b = new Area(null, 1, false);
            final Area c = new Area(null, 2, false);
            a.join(b);
            b.join(c);
            assertSame(c, a.current());
            Areas.begin(true);
            Lane.reach(a);
            assertTrue(c.isWanted() && !a.isWanted());
            Lane.over();
            assertTrue(!c.isWanted());
            Areas.end();
        });
    }
}
