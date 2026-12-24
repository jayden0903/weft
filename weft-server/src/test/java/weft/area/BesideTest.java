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
                assertFalse(Crew.beside(new Pieces()));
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
