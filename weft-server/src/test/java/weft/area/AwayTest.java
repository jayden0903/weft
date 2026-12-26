package weft.area;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** A tick with nothing to share is one without other threads. */
class AwayTest {

    private static void asServerThread(final Runnable test) throws InterruptedException {
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread server = new TickThread(() -> {
            try {
                test.run();
            } catch (final Throwable thrown) {
                failure.set(thrown);
            } finally {
                Crew.stop();
            }
        }, "Server thread of a test");
        server.start();
        server.join();
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
    }

    private static boolean sleeps(final AreaThread thread) {
        final long until = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < until) {
            if (thread.getState() == Thread.State.WAITING) {
                return true;
            }
            Thread.onSpinWait();
        }
        return false;
    }

    @Test
    void nobodyIsWokenWhileTheyAreAway() throws InterruptedException {
        asServerThread(() -> {
            Crew.start(3);
            final AreaThread[] helpers = Crew.threads();
            Crew.hold();
            Crew.sendAway(true);
            assertTrue(Crew.areAway());
            assertEquals(1, Crew.parallelism());
            assertEquals(1, Crew.teamSize());
            assertEquals(4, Crew.given());
            assertFalse(Crew.isHolding());
            for (final AreaThread helper : helpers) {
                assertTrue(sleeps(helper));
            }
            Crew.expectWork(1_000_000_000L);
            Crew.hold();
            Crew.keep(3);
            Crew.aside(() -> {
                throw new AssertionError("nobody is there");
            }, 1);
            assertFalse(Crew.send(() -> { }), "whoever has it does it itself");
            for (final AreaThread helper : helpers) {
                assertSame(Thread.State.WAITING, helper.getState());
            }
            Crew.release();
            Crew.sendAway(false);
            assertEquals(4, Crew.parallelism());
            final CountDownLatch done = new CountDownLatch(1);
            assertTrue(Crew.send(done::countDown));
            try {
                assertTrue(done.await(5, TimeUnit.SECONDS));
            } catch (final InterruptedException e) {
                throw new AssertionError(e);
            }
        });
    }

    @Test
    void theNumberOfThreadsIsAnotherQuestion() throws InterruptedException {
        asServerThread(() -> {
            Crew.start(3);
            Crew.sendAway(true);
            Crew.use(0); // back to one thread after an exception
            assertFalse(Crew.areAway());
            assertEquals(1, Crew.given());
            Crew.sendAway(true);
            Crew.sendAway(false);
            assertEquals(1, Crew.parallelism());
            Crew.use(2);
            assertEquals(3, Crew.parallelism());
            assertEquals(3, Crew.given());
        });
    }

    @Test
    void anAreaIsACrowdIfAllAreDoneSooner() {
        assertTrue(AreaRun.isCrowd(10.0, 1.7, 11.0, 1.0, 0.0, 4, false), "one that is dearer than all others together");
        assertFalse(AreaRun.isCrowd(5.0, 1.7, 40.0, 5.0, 0.0, 4, false), "many that can run beside each other");
        assertFalse(AreaRun.isCrowd(5.0, 1.7, 9.0, 4.0, 0.0, 4, false));
        assertFalse(AreaRun.isCrowd(8.0, 1.7, 8.0, 0.0, 10.0, 4, false), "the server thread has another one for so long, and one of the others can run this one meanwhile");
        assertTrue(AreaRun.isCrowd(20.0, 1.7, 20.0, 0.0, 2.0, 4, false));
        assertFalse(AreaRun.isCrowd(10.0, 1.7, 14.0, 4.0, 0.0, 4, false));
        assertTrue(AreaRun.isCrowd(10.0, 1.7, 14.0, 4.0, 0.0, 4, true), "it stays one if little has changed");
        assertTrue(AreaRun.isCrowd(8.0, 1.2, 8.2, 0.2, 0.0, 4, false), "a town keeps its team when somebody goes to another world, even if only its players and its tracker are shared");
    }
}
