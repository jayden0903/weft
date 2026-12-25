package weft.area;

import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpreadTest {

    private static final int VIEW = 10;

    private static int most(final int[][] chunks) {
        final Long2IntMap squares = new Long2IntOpenHashMap();
        for (final int[] chunk : chunks) {
            Spread.add(squares, chunk[0], chunk[1]);
        }
        return Spread.most(squares, Spread.near(VIEW));
    }

    private static int[][] random(final Random random, final int players, final int chunks) {
        final int[][] at = new int[players][];
        Arrays.setAll(at, i -> new int[]{random.nextInt(chunks) - chunks / 2, random.nextInt(chunks) - chunks / 2});
        return at;
    }

    @Test
    void oneCrowdIsOnePlace() {
        assertEquals(100, most(random(new Random(3L), 100, 25)));
        assertFalse(Spread.isWide(100, 100, false));
    }

    @Test
    void aRowOfPlayersIsOnePlace() {
        final int[][] chunks = new int[50][];
        Arrays.setAll(chunks, i -> new int[]{(i - 25) * 31, i});
        assertEquals(50, most(chunks));
    }

    @Test
    void whoseLandCanTouchIsNeverApart() {
        final Random random = new Random(5L);
        final int reach = 2 * VIEW + 11;
        for (int i = 0; i < 100_000; ++i) {
            final int x = random.nextInt(3_700_000) - 1_850_000;
            final int z = random.nextInt(3_700_000) - 1_850_000;
            assertEquals(2, most(new int[][]{{x, z}, {x + random.nextInt(2 * reach + 1) - reach, z + random.nextInt(2 * reach + 1) - reach}}));
            assertEquals(1, most(new int[][]{{x, z}, {x + 36 + random.nextInt(1_000), z}}));
        }
    }

    /** Against the simplest way to count them. */
    @Test
    void placesAreCountedRightly() {
        final Random random = new Random(7L);
        final int near = Spread.near(VIEW);
        for (int round = 0; round < 2_000; ++round) {
            final int[][] at = random(random, 2 + random.nextInt(60), 20 + random.nextInt(600));
            final int[] place = new int[at.length];
            Arrays.setAll(place, i -> i);
            for (boolean changed = true; changed; ) {
                changed = false;
                for (int i = 0; i < at.length; ++i) {
                    for (int j = 0; j < at.length; ++j) {
                        if (place[j] < place[i] && Math.abs((at[i][0] >> 2) - (at[j][0] >> 2)) <= near && Math.abs((at[i][1] >> 2) - (at[j][1] >> 2)) <= near) {
                            place[i] = place[j];
                            changed = true;
                        }
                    }
                }
            }
            final int[] players = new int[at.length];
            Arrays.stream(place).forEach(i -> ++players[i]);
            assertEquals(Arrays.stream(players).max().getAsInt(), most(at));
        }
    }

    @Test
    void farApartIsWide() {
        final int[][] chunks = new int[120][];
        Arrays.setAll(chunks, i -> new int[]{i % 12 * 100 - 600, i / 12 * 100 - 500});
        assertEquals(1, most(chunks));
        assertTrue(Spread.isWide(120, 1, false));
        assertTrue(Spread.isWide(100, 50, false));
        assertFalse(Spread.isWide(100, 51, false));
        assertTrue(Spread.isWide(100, 60, true), "a little longer");
        assertFalse(Spread.isWide(100, 61, true));
        assertFalse(Spread.isWide(1, 1, true));
        assertFalse(Spread.isWide(0, 0, true));
    }
}
