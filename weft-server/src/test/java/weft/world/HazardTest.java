package weft.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.SimpleThreadUnsafeRandom;
import net.minecraft.util.RandomSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Compares the random ticks that {@link Hazard} finds with Paper's dice. The random source is the one the server uses. */
class HazardTest {

    /** Ticking blocks per section: the common sizes, the extremes, and enough of them to have several successes per tick. */
    private static final int[] SECTIONS = {
        0, 1, 7, 200, 0, 4095, 4096, 1, 7, 200, 0, 0, 1, 7, 200, 3, 30, 900, 0, 1, 7, 200, 256, 512, 0, 1, 7, 200, 64, 128
    };
    /** After a success in the first of these sections the second one has other blocks, in the same tick. */
    private static final int CHANGING = 3;
    private static final int CHANGED = 9;

    /** What happened in many ticks. */
    private static final class Counts {
        final long[] perSection = new long[SECTIONS.length];
        final long[] perTick = new long[12]; // ticks with 0, 1, 2, .. successes in the sections that do not succeed nearly always
        final long[] position = new long[8]; // where in the list of a section the block was
        long pairs; // successes in two neighbouring ticks of the same section
        long ice;
    }

    private interface Dice {
        /** One tick of a chunk. */
        void tick(int[] sections, int speed, Counts counts, int[] hits);
    }

    private static final class PaperDice implements Dice {
        private final RandomSource random = new SimpleThreadUnsafeRandom(1L);

        @Override
        public void tick(final int[] sections, final int speed, final Counts counts, final int[] hits) {
            for (int i = 0; i < speed; i++) {
                if (this.random.nextInt(48) == 0) {
                    counts.ice++;
                }
            }
            for (int section = 0; section < sections.length; section++) {
                for (int i = 0; i < speed && sections[section] > 0; i++) {
                    final int index = this.random.nextInt() & 4095;
                    if (index < sections[section]) {
                        success(sections, section, index, counts, hits);
                    }
                }
            }
        }
    }

    /** The same steps as RandomTicks.tick and walk. */
    private static final class HazardDice implements Dice {
        private static final double ICE = Hazard.of(1.0 / 48.0);
        private final RandomSource random = new SimpleThreadUnsafeRandom(2L);
        private final Hazard hazard = new Hazard(this.random);

        @Override
        public void tick(final int[] sections, final int speed, final Counts counts, final int[] hits) {
            double total = ICE;
            for (final int blocks : sections) {
                total += RandomTicks.perSection(blocks);
            }
            if (this.hazard.passes(total * speed)) {
                return;
            }
            for (int i = 0; i < speed; i++) {
                if (this.hazard.hits(ICE)) {
                    counts.ice++;
                }
            }
            for (int section = 0; section < sections.length; section++) {
                for (int i = 0; i < speed && sections[section] > 0; i++) {
                    if (this.hazard.hits(RandomTicks.perSection(sections[section]))) {
                        success(sections, section, this.random.nextInt(sections[section]), counts, hits);
                    }
                }
            }
        }
    }

    /** The same steps as TickTable.visit: two kinds of rolls in many chunks at once, and only a chunk with a success is looked at. */
    private static final class GroupDice {
        private final RandomSource random = new SimpleThreadUnsafeRandom(3L);
        private final Hazard ticks = new Hazard(this.random);
        private final Hazard starts = new Hazard(new SimpleThreadUnsafeRandom(4L));

        /** Each chunk has the rolls tickRisks[chunk * 3 ..] and one start. */
        void tick(final double[] tickRisks, final double[] startRisks, final long[] tickCounts, final long[] startCounts) {
            final int chunks = startRisks.length;
            final double[] sums = new double[chunks];
            for (int i = 0; i < tickRisks.length; i++) {
                sums[i / 3] += tickRisks[i];
            }
            for (int chunk = 0; chunk < chunks; chunk++) {
                chunk = Hazard.passAll(this.ticks, sums, this.starts, startRisks, chunk, chunks);
                if (chunk == chunks) {
                    return;
                }
                if (this.starts.hits(startRisks[chunk])) {
                    startCounts[chunk]++;
                }
                if (!this.ticks.passes(sums[chunk])) {
                    for (int i = 3 * chunk; i < 3 * chunk + 3; i++) {
                        if (this.ticks.hits(tickRisks[i])) {
                            tickCounts[i]++;
                        }
                    }
                }
            }
        }
    }

    @Test
    void sameDistributionInGroups() {
        final int chunks = 40;
        final int rounds = 2_000_000;
        final RandomSource random = new SimpleThreadUnsafeRandom(5L);
        final double[] tickChances = new double[3 * chunks];
        final double[] startChances = new double[chunks];
        for (int i = 0; i < tickChances.length; i++) {
            tickChances[i] = i % 7 == 0 ? 0.0 : i == 50 ? 1.0 : random.nextInt(200) / 4096.0;
        }
        for (int i = 0; i < chunks; i++) {
            startChances[i] = i % 5 == 0 ? 0.0 : i % 11 == 0 ? 0.9 : random.nextInt(100) / 1000.0;
        }
        final long[][] dice = {new long[3 * chunks], new long[chunks]};
        final long[][] group = {new long[3 * chunks], new long[chunks]};
        final GroupDice groupDice = new GroupDice();
        final double[] tickRisks = java.util.Arrays.stream(tickChances).map(Hazard::of).toArray();
        final double[] startRisks = java.util.Arrays.stream(startChances).map(Hazard::of).toArray();
        for (int round = 0; round < rounds; round++) {
            for (int i = 0; i < tickChances.length; i++) {
                if (random.nextInt(4096) < tickChances[i] * 4096.0) {
                    dice[0][i]++;
                }
            }
            for (int i = 0; i < chunks; i++) {
                if (random.nextInt(1000) < Math.round(startChances[i] * 1000.0)) {
                    dice[1][i]++;
                }
            }
            groupDice.tick(tickRisks, startRisks, group[0], group[1]);
        }
        assertEquals(rounds, group[0][50]);
        assertSame("ticks in groups", dice[0], group[0]);
        assertSame("starts in groups", dice[1], group[1]);
    }

    private static void success(final int[] sections, final int section, final int index, final Counts counts, final int[] hits) {
        counts.perSection[section]++;
        hits[section]++;
        if (sections[section] == 200) {
            counts.position[index / 25]++;
        }
        if (section == CHANGING) {
            sections[CHANGED] = 1000;
        }
    }

    private static Counts simulate(final Dice dice, final int[] chunk, final int ticks, final int speed) {
        final Counts counts = new Counts();
        final int[] sections = new int[chunk.length];
        int[] last = new int[chunk.length];
        for (int tick = 0; tick < ticks; tick++) {
            System.arraycopy(chunk, 0, sections, 0, chunk.length);
            final int[] hits = new int[chunk.length];
            dice.tick(sections, speed, counts, hits);
            int sum = 0;
            for (int i = 0; i < chunk.length; i++) {
                if (chunk[i] < 4000) {
                    sum += hits[i];
                    if (hits[i] != 0 && last[i] != 0) {
                        counts.pairs++;
                    }
                }
            }
            counts.perTick[Math.min(sum, counts.perTick.length - 1)]++;
            last = hits;
        }
        return counts;
    }

    /** Two samples of the same size: the sum of (a - b)^2 / (a + b) has a chi-square distribution. */
    private static void assertSame(final String what, final long[] a, final long[] b) {
        double chiSquare = 0.0;
        int degrees = 0;
        for (int i = 0; i < a.length; i++) {
            if (a[i] + b[i] >= 20) {
                chiSquare += (double)(a[i] - b[i]) * (a[i] - b[i]) / (a[i] + b[i]);
                degrees++;
            }
        }
        // Wilson-Hilferty: the cube root of chiSquare / degrees is nearly normal. 3.1 is p = 0.001.
        final double variance = 2.0 / (9.0 * degrees);
        final double deviation = (Math.cbrt(chiSquare / degrees) - (1.0 - variance)) / Math.sqrt(variance);
        System.out.printf("%s: chi-square %.1f with %d degrees, %.2f sigma%n", what, chiSquare, degrees, deviation);
        assertTrue(deviation < 3.1, what + " differs: chi-square " + chiSquare + " with " + degrees + " degrees");
    }

    @ParameterizedTest
    @CsvSource({"10000000, 1", "10000000, 3", "300000, 100"})
    void sameDistributionAsDice(final int ticks, final int speed) {
        final Counts paper = simulate(new PaperDice(), SECTIONS, ticks, speed);
        final Counts hazard = simulate(new HazardDice(), SECTIONS, ticks, speed);
        // a full section always succeeds
        assertEquals((long)ticks * speed, paper.perSection[6]);
        assertEquals((long)ticks * speed, hazard.perSection[6]);
        assertSame("successes per section, speed " + speed, paper.perSection, hazard.perSection);
        assertSame("successes per tick, speed " + speed, paper.perTick, hazard.perTick);
        assertSame("index in the list, speed " + speed, paper.position, hazard.position);
        assertSame("ice and pairs of ticks, speed " + speed, new long[] {paper.ice, paper.pairs}, new long[] {hazard.ice, hazard.pairs});
    }

    /** A usual chunk, where most ticks have no success at all and what is left is carried on for many ticks. */
    @Test
    void sameDistributionInQuietChunk() {
        final int[] quiet = new int[24];
        quiet[7] = 150;
        quiet[8] = 50;
        quiet[2] = 1;
        final Counts paper = simulate(new PaperDice(), quiet, 20_000_000, 3);
        final Counts hazard = simulate(new HazardDice(), quiet, 20_000_000, 3);
        assertSame("successes per section, quiet", paper.perSection, hazard.perSection);
        assertSame("successes per tick, quiet", paper.perTick, hazard.perTick);
        assertSame("ice and pairs of ticks, quiet", new long[] {paper.ice, paper.pairs}, new long[] {hazard.ice, hazard.pairs});
    }
}
