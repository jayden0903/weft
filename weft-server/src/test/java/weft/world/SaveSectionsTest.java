package weft.world;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Renumbers random storages and compares them with one value after the other. */
class SaveSectionsTest {

    private final SplittableRandom random = new SplittableRandom(5L);

    private static long[] pack(final int[] values, final int bits) {
        final int perWord = 64 / bits;
        final long[] words = new long[(values.length + perWord - 1) / perWord];
        for (int i = 0; i < values.length; ++i) {
            words[i / perWord] |= (long) values[i] << i % perWord * bits;
        }
        return words;
    }

    @Test
    void valuesAreNumberedInTheOrderTheyComeIn() {
        for (int round = 0; round < 3_000; ++round) {
            final int bits = 1 + this.random.nextInt(8);
            final int size = this.random.nextBoolean() ? 4096 : 64;
            final int kinds = 1 + this.random.nextInt(1 << bits);
            final int run = 1 + this.random.nextInt(200);
            final int[] values = new int[size];
            for (int i = 0; i < size; ++i) {
                values[i] = i > 0 && this.random.nextInt(run) != 0 ? values[i - 1] : this.random.nextInt(kinds);
            }
            final List<Integer> expected = new ArrayList<>();
            final int[] renumbered = new int[size];
            for (int i = 0; i < size; ++i) {
                if (!expected.contains(values[i])) {
                    expected.add(values[i]);
                }
                renumbered[i] = expected.indexOf(values[i]);
            }

            final long[] words = pack(values, bits);
            final int[] order = new int[1 << bits];
            final int[] ids = SaveSections.order(words, bits, size, kinds, order);
            assertEquals(expected, Arrays.stream(order, 0, expected.size()).boxed().toList());
            for (int i = 0; i < expected.size(); ++i) {
                assertEquals(i + 1, ids[order[i]]);
            }
            final int least = Math.max(1, 32 - Integer.numberOfLeadingZeros(expected.size() - 1));
            for (final int newBits : new int[] {least, Math.max(least, 4), bits, 9}) {
                if (newBits >= least) {
                    assertArrayEquals(pack(renumbered, newBits), SaveSections.renumber(words, bits, size, ids, newBits), bits + " to " + newBits);
                }
            }
        }
    }
}
