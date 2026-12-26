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
        assertEquals(8.0E6, trial.middle(true));
        assertEquals(10.0E6, trial.middle(false));
    }

    /** What a server does by itself, tick by tick: harder and easier for some seconds, and each tick another one. */
    private static double[] fight(final long seed) {
        final java.util.Random random = new java.util.Random(seed);
        final double[] ticks = new double[BlockTrial.TICKS + 20];
        double level = 0.0;
        for (int i = 0; i < ticks.length; ++i) {
            level = 0.97 * level + 0.07 * random.nextGaussian();
            ticks[i] = 9.0E6 * Math.exp(level + 0.2 * random.nextGaussian()) * (i % 20 == 0 ? 2.0 : 1.0);
        }
        return ticks;
    }

    private static double wrongBy(final boolean fine) {
        double sum = 0.0;
        for (int seed = 0; seed < 400; ++seed) {
            final double[] ticks = fight(seed);
            final BlockTrial trial = new BlockTrial();
            trial.start(false, fine);
            for (int tick = 0; trial.isRunning(); ++tick) {
                trial.add(tick % BlockTrial.CYCLE, (long)ticks[tick]);
            }
            sum += Math.pow(Math.log(trial.faster()), 2);
        }
        return Math.sqrt(sum / 400);
    }

    @Test
    void shortBlocksAreLessOftenWrong() {
        final double coarse = wrongBy(false);
        final double fine = wrongBy(true);
        assertTrue(fine < 0.75 * coarse, fine + " and " + coarse);
    }

    @Test
    void theFineWay() {
        final BlockTrial trial = new BlockTrial();
        trial.start(false, true);
        int ticks = 0;
        int others = 0;
        for (; trial.isRunning(); ++ticks) {
            others += trial.isOther() ? 1 : 0;
            assertTrue(trial.block() < BlockTrial.MOST_BLOCKS && trial.inBlock() < trial.length());
            trial.add(ticks % BlockTrial.CYCLE, trial.inBlock() < BlockTrial.WARM ? 900_000_000L : trial.isOther() ? 9_000_000L : 10_000_000L);
        }
        assertEquals(trial.blocks() * trial.length(), ticks);
        assertEquals(ticks, 2 * others);
        assertEquals(others, trial.others());
        assertTrue(trial.isWhole());
        assertEquals(10.0 / 9.0, trial.faster(), 1.0E-6);
        assertEquals(9.0E6, trial.middle(true));
        assertEquals(10.0E6, trial.middle(false));
        assertEquals(0, trial.votes());
        trial.start(false, true);
        for (ticks = 0; trial.isRunning(); ++ticks) {
            trial.add(ticks % BlockTrial.CYCLE, trial.isOther() ? 20_000_000L : 10_000_000L);
        }
        assertEquals(trial.blocks() * trial.length() / 2, ticks, "clear after the half");
        assertFalse(trial.isWhole());
        assertEquals(20, trial.votes());
        trial.start(false);
        assertEquals(BlockTrial.BLOCK, trial.length());
        assertEquals(0, trial.counted());
    }

    @Test
    void theFineWayGivesUpToo() {
        final BlockTrial trial = new BlockTrial();
        trial.start(false, true);
        int others = 0;
        for (int tick = 0; trial.isRunning(); ++tick) {
            final long nanos = trial.isOther() ? 250_000_000L : 80_000_000L;
            if (trial.isOther() && ++others > 0 && trial.isTooDear(nanos)) {
                break;
            }
            trial.add(tick % BlockTrial.CYCLE, nanos);
        }
        assertEquals(2, others);
        trial.start(false, true);
        for (int tick = 0; trial.isRunning(); ++tick) {
            final long nanos = tick % 5 == 0 ? 60_000_000L : 12_000_000L;
            assertFalse(trial.isOther() && trial.isTooDear(nanos), "as long in every way");
            trial.add(tick % BlockTrial.CYCLE, nanos);
        }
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
