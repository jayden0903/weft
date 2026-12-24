package weft.team;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoudTurnsTest {

    private static LoudTurns of(final double part, final byte... how) {
        final LoudTurns loud = new LoudTurns();
        loud.prepare(how.length, Math.max(8, how.length), part);
        loud.on = true;
        System.arraycopy(how, 0, loud.how, 0, how.length);
        loud.collect(how.length);
        return loud;
    }

    @Test
    void theyKeepTheOrderOfTheList() {
        final LoudTurns loud = of(0.5, LoudTurns.QUIET, LoudTurns.ALONE, LoudTurns.FENCE, LoudTurns.BESIDE, LoudTurns.QUIET, LoudTurns.BESIDE);
        assertArrayEquals(new int[] {1, 3, 5}, Arrays.copyOf(loud.places, loud.count));
    }

    @Test
    void nothingIsLeftOfThePassBefore() {
        final LoudTurns loud = of(0.5, LoudTurns.BESIDE, LoudTurns.BESIDE, LoudTurns.ALONE);
        loud.prepare(3, 8, 0.5);
        assertArrayEquals(new byte[3], Arrays.copyOf(loud.how, 3));
        assertEquals(0, loud.count);
    }

    @Test
    void everyQuietTurnBelongsToOneThread() {
        for (final double part : new double[] {0.0, 0.03, 0.2, 1.0}) {
            for (int threads = 1; threads <= 7; ++threads) {
                for (final int count : new int[] {0, 1, 5, 100, 943}) {
                    final LoudTurns loud = of(part, LoudTurns.BESIDE);
                    int before = 0;
                    for (int thread = 0; thread < threads; ++thread) {
                        final int end = loud.end(thread, count, threads);
                        assertTrue(end >= before);
                        before = end;
                    }
                    assertEquals(count, before);
                    assertTrue(threads == 1 || loud.end(0, count, threads) <= count / threads);
                }
            }
        }
    }

    @Test
    void theMainThreadGetsLessTheMoreIsLoud() {
        final LoudTurns.Share share = new LoudTurns.Share();
        assertEquals(0.25, share.part(4), 1e-9);
        for (int i = 0; i < 500; ++i) {
            share.took(100_000L, 900_000L);
            if (i % 10 == 0) {
                share.took(9_000_000L, 900_000L); // a pause
            }
        }
        assertEquals(150.0 / 900.0, share.part(4), 0.02); // 100 loud and 150 quiet, the others 250 each
        for (int i = 0; i < 500; ++i) {
            share.took(500_000L, 500_000L);
        }
        assertEquals(0.0, share.part(4), 1e-6);
    }
}
