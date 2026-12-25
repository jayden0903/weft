package weft.area;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BesideTest {

    private static final class Pieces extends Beside {

        final AtomicInteger ran = new AtomicInteger();

        final class One extends Piece {
            final int number;
            int runs; // not volatile: finish has to show it

            One(final int number) {
                this.number = number;
            }

            @Override
            protected void run(final int slot) {
                if (this.number < 0) {
                    throw new IllegalArgumentException();
                }
                ++this.runs;
                Pieces.this.ran.getAndIncrement();
            }

            @Override
            protected boolean waits() {
                return this.number % 7 == 3;
            }
        }

        Pieces() {
            super(null, 0);
        }

        void put(final int number) {
            this.add(new One(number));
        }

        int runs(final int index) {
            return ((One)this.piece(index)).runs;
        }

        void finishOnly(final int rest) {
            this.finish(piece -> ((One)piece).number % 5 == rest);
        }

        final java.util.ArrayList<Integer> out = new java.util.ArrayList<>();
        /** A listener that is called for this piece comes back. */
        int nested = -1;

        void send() {
            if (this.isBusy()) {
                return;
            }
            this.finish();
            this.handOut(piece -> {
                final int number = ((One)piece).number;
                if (number == this.nested) {
                    this.send();
                }
                this.out.add(number);
            });
        }

        boolean waitsForSomething() {
            return this.hasUnsent();
        }

        void end() {
            this.close();
            this.leave();
        }
    }

    /** A plugin that listens to a packet calls an event: what is behind that packet must not overtake it. */
    @Test
    void whatComesAfterAPieceStaysBehindItWhenAListenerComesBack() throws InterruptedException {
        onMain(() -> {
            Crew.start(2);
            for (int round = 0; round < 200; ++round) {
                final Pieces pieces = new Pieces();
                assertTrue(Crew.beside(pieces));
                pieces.nested = round % 9;
                final java.util.ArrayList<Integer> expected = new java.util.ArrayList<>();
                for (int i = 0; i < 9; ++i) {
                    pieces.put(i);
                    expected.add(i);
                    if (i == 4) {
                        pieces.send();
                        assertFalse(pieces.waitsForSomething());
                    }
                }
                assertTrue(pieces.waitsForSomething());
                pieces.send();
                assertFalse(pieces.waitsForSomething());
                assertEquals(expected, pieces.out);
                pieces.end();
            }
            Crew.stop();
        });
    }

    @Test
    void everyPieceRunsOnce() throws InterruptedException {
        onMain(() -> {
            Crew.start(3);
            Crew.keep(3);
            for (int round = 0; round < 3_000; ++round) {
                final Pieces pieces = new Pieces();
                assertTrue(Crew.beside(pieces));
                final int size = round % 60;
                for (int i = 0; i < size; ++i) {
                    pieces.put(i);
                    if (i == 20) {
                        pieces.finishOnly(round % 5);
                        for (int k = round % 5; k <= i; k += 5) {
                            assertEquals(1, pieces.runs(k));
                        }
                    } else if (i == 40) {
                        pieces.finish();
                        assertEquals(41, pieces.ran.get());
                    }
                }
                pieces.finish();
                for (int i = 0; i < size; ++i) {
                    assertEquals(1, pieces.runs(i));
                }
                pieces.end();
            }
            Crew.keep(0);
            Crew.stop();
        });
    }

    @Test
    void aFailureReachesTheMainThread() throws InterruptedException {
        onMain(() -> {
            Crew.start(2);
            for (int round = 0; round < 200; ++round) {
                final Pieces pieces = new Pieces();
                assertTrue(Crew.beside(pieces));
                pieces.put(1);
                pieces.put(-1);
                pieces.put(2);
                assertThrows(IllegalArgumentException.class, pieces::finish);
                pieces.end();
            }
            Crew.stop();
            assertFalse(Crew.beside(new Pieces())); // no threads
        });
    }

    /** Several works at a time that end in any order, and one of them never closes while the others are taken. */
    @Test
    void severalAtATime() throws InterruptedException {
        onMain(() -> {
            Crew.start(3);
            Crew.keep(3);
            final java.util.Random random = new java.util.Random(5L);
            for (int round = 0; round < 3_000; ++round) {
                final java.util.List<Pieces> all = new java.util.ArrayList<>();
                final java.util.Map<Pieces, Integer> sizes = new java.util.IdentityHashMap<>();
                for (int step = 0; step < 60; ++step) {
                    if (all.isEmpty() || all.size() < 8 && random.nextInt(6) == 0) {
                        final Pieces pieces = new Pieces();
                        assertTrue(Crew.beside(pieces));
                        all.add(pieces);
                        sizes.put(pieces, 0);
                    }
                    final Pieces pieces = all.get(random.nextInt(all.size()));
                    if (random.nextInt(9) == 0) {
                        this.endAll(pieces, sizes.get(pieces));
                        all.remove(pieces);
                    } else {
                        pieces.put(sizes.merge(pieces, 1, Integer::sum) - 1);
                    }
                }
                while (all.size() < 8) {
                    final Pieces pieces = new Pieces();
                    assertTrue(Crew.beside(pieces));
                    all.add(pieces);
                    sizes.put(pieces, 0);
                }
                assertFalse(Crew.beside(new Pieces()));
                java.util.Collections.shuffle(all, random);
                all.forEach(pieces -> this.endAll(pieces, sizes.get(pieces)));
            }
            Crew.keep(0);
            Crew.stop();
        });
    }

    private void endAll(final Pieces pieces, final int size) {
        pieces.finish();
        assertEquals(size, pieces.ran.get());
        for (int i = 0; i < size; ++i) {
            assertEquals(1, pieces.runs(i));
        }
        pieces.end();
    }

    /** What the main thread has not come to yet is done by the others, also in works behind one that stays open and has nothing. */
    @Test
    void aWorkBehindAnOpenOneIsDone() throws InterruptedException {
        onMain(() -> {
            Crew.start(2);
            Crew.keep(2);
            for (int round = 0; round < 500; ++round) {
                final Pieces open = new Pieces();
                final Pieces behind = new Pieces();
                assertTrue(Crew.beside(open));
                assertTrue(Crew.beside(behind));
                for (int i = 0; i < 4; ++i) {
                    (i % 2 == 0 ? behind : open).put(0);
                }
                final long start = System.nanoTime();
                while ((open.ran.get() != 2 || behind.ran.get() != 2) && System.nanoTime() - start < 5_000_000_000L) {
                    Thread.onSpinWait();
                }
                assertEquals(2, open.ran.get());
                assertEquals(2, behind.ran.get());
                open.finish();
                open.end();
                behind.finish();
                behind.end();
            }
            Crew.keep(0);
            Crew.stop();
        });
    }

    private static final class Closed extends Beside {

        final java.util.concurrent.CountDownLatch opens = new java.util.concurrent.CountDownLatch(1);

        Closed() {
            super(null, 0);
        }

        void put() {
            this.add(new Piece() {
                @Override
                protected void run(final int slot) {
                    try {
                        Closed.this.opens.await();
                    } catch (final InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                }
            });
        }

        void end() {
            this.opens.countDown();
            this.finish();
            this.close();
            this.leave();
        }
    }

    /** A team can be smaller than the server's number of threads. Whoever does not belong to it must not go round and round while it has pieces. */
    @Test
    void whoIsOneTooManySleeps() throws InterruptedException {
        onMain(() -> {
            Crew.start(Runtime.getRuntime().availableProcessors() + 1);
            final int team = Crew.teamSize();
            org.junit.jupiter.api.Assumptions.assumeTrue(team < Crew.parallelism());
            final Closed work = new Closed();
            assertTrue(Crew.beside(work));
            for (int i = 0; i < 3 * team; ++i) {
                work.put();
            }
            Crew.hold();
            Crew.spread(Crew.parallelism());
            try {
                Thread.sleep(50L);
                Crew.release();
                Thread.sleep(200L);
            } catch (final InterruptedException e) {
                throw new IllegalStateException(e);
            }
            final Thread.State state = Crew.threads()[Crew.threads().length - 1].getState();
            work.end();
            Crew.stop();
            assertEquals(Thread.State.WAITING, state);
        });
    }

    /** Between two ticks nobody holds them, and they sleep. */
    @Test
    void theFirstThreadWakesTheOthersAlsoWhenNobodyHoldsThem() throws InterruptedException {
        onMain(() -> {
            Crew.start(4);
            for (int round = 0; round < 100; ++round) {
                Crew.release();
                for (final AreaThread thread : Crew.threads()) {
                    while (thread.getState() != Thread.State.WAITING) {
                        Thread.onSpinWait();
                    }
                }
                final AtomicInteger came = new AtomicInteger();
                Crew.publish(new Work() {
                    @Override
                    protected void work() {
                        if (came.getAndIncrement() == 0) {
                            Crew.spread(4);
                        }
                    }
                }, 1);
                final long start = System.nanoTime();
                while (came.get() != 4 && System.nanoTime() - start < 5_000_000_000L) {
                    Thread.onSpinWait();
                }
                Crew.withdraw();
                assertEquals(4, came.get());
            }
            Crew.stop();
        });
    }

    /** Each on its own thread, or on the last one there is, also while they work on something together and while they sleep. */
    @Test
    void everySmallJobFindsItsThread() throws InterruptedException {
        onMain(() -> {
            for (int threads = 1; threads <= 4; ++threads) {
                Crew.start(threads);
                for (int round = 0; round < 2_000; ++round) {
                    final int index = round % 3;
                    final AtomicInteger slot = new AtomicInteger();
                    final Pieces pieces = new Pieces();
                    if (round % 2 == 0) {
                        assertTrue(Crew.beside(pieces));
                        pieces.put(1);
                    }
                    if (round % 7 == 0) {
                        Crew.release();
                    }
                    Crew.aside(() -> slot.set(Crew.slot()), index);
                    final long start = System.nanoTime();
                    while (slot.get() == 0 && System.nanoTime() - start < 5_000_000_000L) {
                        Thread.onSpinWait();
                    }
                    assertEquals(Math.min(index, threads - 1) + 1, slot.get());
                    if (round % 2 == 0) {
                        pieces.finish();
                        pieces.end();
                    }
                }
                Crew.stop();
            }
        });
    }

    /** Also if a helper is still looking for a piece of the last round when the next one begins, and if one of them fails. */
    @Test
    void everyPieceOfASplitJobRunsOnceAndNoneAfterItsEnd() throws InterruptedException {
        onMain(() -> {
            final AtomicInteger[] runs = new AtomicInteger[41];
            final int[] seen = new int[runs.length]; // not volatile: the end of the job has to show it
            for (int i = 0; i < runs.length; ++i) {
                runs[i] = new AtomicInteger();
            }
            final AtomicInteger now = new AtomicInteger(-1);
            final AtomicInteger others = new AtomicInteger();
            final AtomicReference<Throwable> wrong = new AtomicReference<>();
            final Split split = new Split(number -> {
                final int round = now.get();
                runs[number].getAndIncrement();
                seen[number] = round;
                if (Crew.slot() > 1) {
                    others.getAndIncrement();
                }
                for (int i = 0; i < 40; ++i) {
                    Thread.onSpinWait();
                }
                if (round < 0) {
                    wrong.set(new AssertionError("a piece after the end"));
                }
                if (round % 11 == 5 && number == round % 7) {
                    throw new IllegalArgumentException();
                }
            });
            Crew.start(4);
            Crew.hold();
            try {
                for (int round = 0; round < 20_000; ++round) {
                    final int its = round;
                    final int count = round % runs.length;
                    final AtomicInteger state = new AtomicInteger();
                    Crew.aside(() -> {
                        now.set(its);
                        boolean fails = false;
                        try {
                            split.run(count);
                        } catch (final IllegalArgumentException expected) {
                            fails = true;
                        } catch (final Throwable thrown) {
                            wrong.set(thrown);
                        }
                        now.set(-1);
                        state.set(fails ? 2 : 1);
                    });
                    final long start = System.nanoTime();
                    while (state.get() == 0 && System.nanoTime() - start < 5_000_000_000L) {
                        if (round % 3 == 0 && split.has()) {
                            split.take(); // the main thread helps when it needs the result
                        }
                        Thread.onSpinWait();
                    }
                    assertNull(wrong.get());
                    final boolean fails = round % 11 == 5 && round % 7 < count;
                    assertEquals(fails ? 2 : 1, state.get());
                    for (int i = 0; i < runs.length; ++i) {
                        final int ran = runs[i].getAndSet(0);
                        if (!fails) {
                            assertEquals(i < count ? 1 : 0, ran);
                            assertTrue(i >= count || seen[i] == round);
                        } else {
                            assertTrue(ran <= (i < count ? 1 : 0));
                        }
                    }
                }
            } finally {
                Crew.release();
                Crew.stop();
            }
            assertTrue(others.get() > 0);
        });
    }

    /** A small job between two pieces has no area, and the pieces after it have theirs again. */
    @Test
    void aSmallJobBetweenTwoPiecesHasNoArea() throws InterruptedException {
        onMain(() -> {
            final Area area;
            try {
                area = weft.entity.Unsafely.allocate(Area.class);
            } catch (final Exception e) {
                throw new AssertionError(e);
            }
            final AtomicReference<String> wrong = new AtomicReference<>();
            Crew.start(2);
            try {
                for (int round = 0; round < 2_000; ++round) {
                    final AtomicInteger jobs = new AtomicInteger();
                    final AtomicInteger ran = new AtomicInteger();
                    final Beside work = new Beside(area, 0) {
                    };
                    final class One extends Beside.Piece {
                        @Override
                        protected void run(final int slot) {
                            if (slot != 0 && Here.now().area != area) {
                                wrong.set("a piece without its area");
                            }
                            ran.getAndIncrement();
                        }
                    }
                    Crew.hold();
                    assertTrue(Crew.beside(work));
                    work.add(new One());
                    final long begun = System.nanoTime();
                    while (ran.get() == 0 && System.nanoTime() - begun < 5_000_000_000L) {
                        Thread.onSpinWait(); // a helper is in the work now
                    }
                    for (int index = 0; index < 2; ++index) {
                        Crew.aside(() -> {
                            final Here here = Here.now();
                            final weft.state.TurnState turn = weft.state.TurnState.now();
                            if (here.area != null || turn.area != null) {
                                wrong.set("a job with an area");
                            }
                            jobs.getAndIncrement();
                        }, index);
                    }
                    final long start = System.nanoTime();
                    while (jobs.get() < 2 && System.nanoTime() - start < 5_000_000_000L) {
                        Thread.onSpinWait();
                    }
                    assertEquals(2, jobs.get());
                    for (int i = 0; i < 20; ++i) {
                        work.add(new One());
                    }
                    work.finish();
                    work.close();
                    work.leave();
                    Crew.release();
                    assertEquals(21, ran.get());
                    assertNull(wrong.get(), wrong::get);
                }
            } finally {
                Crew.stop(); // also if it fails: other tests look for threads that are left
            }
        });
    }

    private static void onMain(final Runnable test) throws InterruptedException {
        final AtomicReference<Throwable> thrown = new AtomicReference<>();
        final Thread main = new ca.spottedleaf.moonrise.common.util.TickThread(() -> {
            try {
                test.run();
            } catch (final Throwable t) {
                thrown.set(t);
            }
        }, "test main");
        main.start();
        main.join(60_000L);
        assertFalse(main.isAlive(), "hangs");
        assertNull(thrown.get(), () -> thrown.get().toString());
    }
}
