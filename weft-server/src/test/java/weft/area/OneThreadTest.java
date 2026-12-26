package weft.area;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ConcurrentModificationException;
import net.minecraft.server.MinecraftServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** When the server goes back to one thread, and when it does not stay there. */
class OneThreadTest {

    private static final int HELPERS = Crew.THREADS;

    @BeforeEach
    void start() {
        assumeTrue(Areas.ENABLED && OneThread.SWITCH.on() && HELPERS > 0, "needs -Dweft.areas=true, and helpers");
        OneThread.forget();
        Crew.start(HELPERS);
    }

    @AfterEach
    void stop() {
        OneThread.forget();
        Crew.stop();
    }

    /** One tick in which something throws an exception. */
    private static boolean tick(final Throwable thrown) {
        ++MinecraftServer.currentTick;
        OneThread.begin();
        Areas.begin(Crew.parallelism() > 1);
        try {
            return thrown != null && OneThread.spares("somebody", thrown);
        } finally {
            Areas.end();
        }
    }

    private static void ticks(final int count) {
        for (int i = 0; i < count; ++i) {
            tick(null);
        }
    }

    private static Throwable first() {
        return new ConcurrentModificationException();
    }

    private static Throwable second() {
        return new IllegalStateException();
    }

    @Test
    void whatComesOnOneThreadTooIsNotBecauseOfTheThreads() {
        tick(null);
        assertEquals(HELPERS + 1, Crew.parallelism());
        assertTrue(tick(first()), "it stays");
        assertEquals(HELPERS + 1, Crew.parallelism(), "nothing changes in a tick");
        assertFalse(tick(first()), "Paper's way");
        assertEquals(1, Crew.parallelism());
        ticks(150);
        assertEquals(HELPERS + 1, Crew.parallelism());
        assertFalse(tick(first()), "known by now");
        tick(null);
        assertEquals(HELPERS + 1, Crew.parallelism());
    }

    @Test
    void rareOnesCostNothingAndManyLeadToOneThread() {
        for (int i = 0; i < 5; ++i) {
            assertTrue(tick(first()));
            ticks(100);
            assertTrue(OneThread.isOn());
            ticks(20_000); // more than half an hour for every second one
            assertFalse(OneThread.isOn());
        }
        ticks(40_000);
        for (int i = 0; i < OneThread.STRIKES; ++i) {
            assertTrue(tick(i == 1 ? second() : first()));
            ticks(200);
        }
        ticks(100_000);
        assertTrue(OneThread.isOn());
        assertFalse(tick(second()), "it comes here too");
        ticks(2);
        assertFalse(OneThread.isOn(), "so there are not enough any more");
    }

    @Test
    void whatOnlyThreadsCanDoIsForGood() {
        tick(null);
        assertTrue(OneThread.takes(new IllegalStateException()));
        assertFalse(OneThread.isOn(), "not in the middle of a tick");
        ticks(100_000);
        assertTrue(OneThread.isOn());
        assertFalse(Areas.divides());
        assertFalse(OneThread.takes(new IllegalStateException()), "now it stops the server, as in Paper");
    }

    @Test
    void noMemoryIsNotATrial() {
        tick(null);
        assertFalse(OneThread.takes(new RuntimeException(new OutOfMemoryError())));
        assertFalse(tick(new OutOfMemoryError()));
        tick(null);
        assertFalse(OneThread.isOn());
    }

    @Test
    void aloneNothingIsDividedAndNoGateAsks() {
        tick(null);
        tick(first());
        OneThread.begin();
        assertTrue(OneThread.isOn());
        HelperGain.begin();
        assertEquals(1, Crew.parallelism(), "nobody else may take helpers now");
        assertFalse(Areas.divides());
        Areas.begin(true);
        assertFalse(Areas.isRunning() || Areas.isAsking(), "a tick as on Paper");
        Areas.end();
    }

    @Test
    void afterwardsTheNumberOfHelpersIsAskedAgain() {
        assumeTrue(Defaults.GAIN.on() && !weft.team.Team.ALWAYS, "needs the choice of the number");
        try {
            tick(null);
            HelperGain.begin();
            final boolean atOnce = Boolean.parseBoolean(System.getProperty("weft.areas.gain.first", "true"));
            final int first = atOnce ? Crew.FIRST + 1 : 1;
            assertEquals(first, Crew.parallelism(), "they help from the start on, or none before a trial");
            Crew.use(HELPERS); // as in a trial
            Areas.stayWhole(false);
            tick(first());
            for (int i = 0; i < 1_000 && (i == 0 || OneThread.isOn()); ++i) {
                tick(null);
                assertTrue(i != 0 || OneThread.isOn());
            }
            assertFalse(OneThread.isOn());
            assertEquals(HELPERS + 1, Crew.parallelism());
            HelperGain.begin();
            assertEquals(first, Crew.parallelism(), "as many as before");
            assertEquals(!atOnce, Areas.areWhole());
            HelperGain.duringWhole();
            HelperGain.end();
        } finally {
            Areas.stayWhole(false);
        }
    }
}
