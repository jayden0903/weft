package weft.area;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockTrialTest {

    private interface Cost {
        double of(int tick, boolean usual);
    }

    private static BlockTrial run(final int first, final int blocks, final Cost cost) {
        return run(first, blocks, false, cost);
    }

    private static BlockTrial run(final int first, final int blocks, final boolean more, final Cost cost) {
        final BlockTrial trial = new BlockTrial();
        assertFalse(trial.isRunning());
        trial.start(more);
        int ticks = 0;
        boolean done = false;
        while (trial.isRunning()) {
            assertFalse(done);
            done = trial.add((first + ticks) % BlockTrial.CYCLE, (long)cost.of(ticks, !trial.isOther()));
            ++ticks;
        }
        assertTrue(done);
        assertEquals(blocks * BlockTrial.BLOCK, ticks);
        return trial;
    }

    @Test
    void uniformGain() {
        final BlockTrial trial = run(7, 4, (tick, usual) -> usual ? 10.0E6 : 8.0E6);
        assertEquals(1.25, trial.faster(), 1.0E-6);
        assertEquals(8.0E6, trial.middle(true, 2));
        assertEquals(10.0E6, trial.middle(false, 2));
    }

    @Test
    void theCycleAndADriftAreNoGain() {
        // one tick in twenty is five times as dear, and everything gets dearer all the time
        final BlockTrial trial = run(3, 4, (tick, usual) -> (1.0E7 + 5.0E4 * tick) * ((tick + 3) % 20 == 0 ? 5.0 : 1.0));
        assertEquals(1.0, trial.faster(), 0.01);
    }

    @Test
    void theFirstTicksOfABlockDoNotCount() {
        final int block = BlockTrial.TICKS / 4;
        final BlockTrial trial = run(0, 4, (tick, usual) -> tick % block < BlockTrial.WARM ? 9.0E8 : usual ? 6.0E6 : 5.0E6);
        assertEquals(1.2, trial.faster(), 1.0E-6);
    }

    /** @return how many ticks ran in the other way until the trial was given up, or -1 if it was not */
    private static int others(final Cost cost) {
        final BlockTrial trial = new BlockTrial();
        trial.start(false);
        for (int tick = 0, others = 0; trial.isRunning(); ++tick) {
            final long nanos = (long)cost.of(tick, !trial.isOther());
            if (trial.isOther()) {
                ++others;
                if (trial.isTooDear(nanos)) {
                    return others;
                }
            }
            trial.add(tick % BlockTrial.CYCLE, nanos);
        }
        return -1;
    }

    @Test
    void whatIsClearEndsSoon() {
        assertEquals(2, others((tick, usual) -> usual ? 8.0E7 : 2.5E8));
        assertEquals(4, others((tick, usual) -> usual ? 1.5E7 : 3.4E7));
        assertEquals(-1, others((tick, usual) -> usual ? 8.0E6 : 2.0E7)); // nobody notices these
        assertEquals(-1, others((tick, usual) -> 5.0E7)); // slow, but not for want of threads
        assertEquals(-1, others((tick, usual) -> tick == 30 ? 3.0E8 : 1.0E7));
    }

    @Test
    void longTicksThatAreThereInEveryWayAreNoReasonToGiveUp() {
        assertEquals(-1, others((tick, usual) -> tick % 7 == 0 ? 6.0E7 : 1.2E7));
        assertTrue(others((tick, usual) -> tick % 7 == 0 ? 6.0E7 : usual ? 1.2E7 : 5.0E7) <= 8);
    }

    @Test
    void whatIsClearAfterTwoBlocksEndsThere() {
        assertEquals(2.0, run(5, 2, (tick, usual) -> usual ? 1.2E7 : 6.0E6).faster(), 1.0E-6);
        assertEquals(0.5, run(5, 2, (tick, usual) -> usual ? 3.0E6 : 6.0E6).faster(), 1.0E-6);
    }

    @Test
    void whoCanNotWinAnyMoreEndsThere() {
        run(5, 2, true, (tick, usual) -> usual ? 1.0E7 : 1.01E7);
        run(5, 4, true, (tick, usual) -> usual ? 1.0E7 : 9.9E6);
        run(5, 4, false, (tick, usual) -> usual ? 1.0E7 : 1.1E7);
        run(5, 2, false, (tick, usual) -> usual ? 1.0E7 : 1.2E7);
        assertEquals(10, run(0, 2, true, (tick, usual) -> usual ? 1.0E7 : tick % 2 == 0 ? 0.8E7 : 1.01E7).votes());
        assertEquals(20, run(0, 4, true, (tick, usual) -> usual ? 1.0E7 : 0.9E7).votes());
        assertEquals(20, run(0, 2, false, (tick, usual) -> usual ? 1.0E7 : 1.3E7).votes());
    }

    @Test
    void someLongTicksInAFightAreNoReasonToGiveUp() {
        assertEquals(-1, others((tick, usual) -> !usual && tick % 9 == 0 ? 7.0E7 : 1.5E7));
        assertTrue(others((tick, usual) -> !usual && tick % 5 == 0 ? 2.0E8 : 1.5E7) > 0);
    }

    @Test
    void aFewDearTicksDoNotDecide() {
        final BlockTrial trial = run(0, 4, (tick, usual) -> !usual && tick % 9 == 0 ? 6.0E7 : usual ? 9.6E6 : 8.0E6);
        assertEquals(1.2, trial.faster(), 0.01);
    }
}
