package weft.area;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockTrialTest {

    private interface Cost {
        double of(int tick, boolean threads);
    }

    private static BlockTrial run(final int first, final Cost cost) {
        final BlockTrial trial = new BlockTrial();
        assertFalse(trial.isRunning());
        trial.start();
        int ticks = 0;
        boolean done = false;
        while (trial.isRunning()) {
            assertFalse(done);
            done = trial.add((first + ticks) % BlockTrial.CYCLE, (long)cost.of(ticks, trial.wantsThreads()));
            ++ticks;
        }
        assertTrue(done);
        assertEquals(BlockTrial.TICKS, ticks);
        return trial;
    }

    @Test
    void uniformGain() {
        final BlockTrial trial = run(7, (tick, threads) -> threads ? 8.0E6 : 10.0E6);
        assertEquals(1.25, trial.gain(), 1.0E-6);
        assertEquals(8_000_000L, trial.middle(true));
        assertEquals(10_000_000L, trial.middle(false));
    }

    @Test
    void theCycleAndADriftAreNoGain() {
        // one tick in twenty is five times as dear, and everything gets dearer all the time
        final BlockTrial trial = run(3, (tick, threads) -> (1.0E7 + 5.0E4 * tick) * ((tick + 3) % 20 == 0 ? 5.0 : 1.0));
        assertEquals(1.0, trial.gain(), 0.01);
    }

    @Test
    void theFirstTicksOfABlockDoNotCount() {
        final int block = BlockTrial.TICKS / 4;
        final BlockTrial trial = run(0, (tick, threads) -> tick % block < BlockTrial.WARM ? 9.0E8 : threads ? 5.0E6 : 6.0E6);
        assertEquals(1.2, trial.gain(), 1.0E-6);
    }

    /** @return how many ticks the server thread did alone until the trial was given up, or -1 if it was not */
    private static int alone(final Cost cost) {
        final BlockTrial trial = new BlockTrial();
        trial.start();
        for (int tick = 0, alone = 0; trial.isRunning(); ++tick) {
            final long nanos = (long)cost.of(tick, trial.wantsThreads());
            if (!trial.wantsThreads()) {
                ++alone;
                if (trial.isTooDear(nanos)) {
                    return alone;
                }
            }
            trial.add(tick % BlockTrial.CYCLE, nanos);
        }
        return -1;
    }

    @Test
    void whatIsClearEndsSoon() {
        assertEquals(2, alone((tick, threads) -> threads ? 8.0E7 : 2.5E8));
        assertEquals(4, alone((tick, threads) -> threads ? 1.5E7 : 3.4E7));
        assertEquals(-1, alone((tick, threads) -> threads ? 8.0E6 : 2.0E7)); // nobody notices these
        assertEquals(-1, alone((tick, threads) -> 5.0E7)); // slow, but not for want of threads
        assertEquals(-1, alone((tick, threads) -> tick == 30 ? 3.0E8 : 1.0E7));
    }

    @Test
    void aFewDearTicksDoNotDecide() {
        final BlockTrial trial = run(0, (tick, threads) -> threads && tick % 9 == 0 ? 6.0E7 : threads ? 8.0E6 : 9.6E6);
        assertEquals(1.2, trial.gain(), 0.01);
    }
}
