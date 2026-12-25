package weft.world;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** How much land comes in a tick follows the length of the last ones, and everybody gets his share. */
public class LandPaceTest {

    private static final long MS = 1_000_000L;

    @Test
    public void shortTicksHoldNothingBack() {
        assertEquals(Double.POSITIVE_INFINITY, LandPace.chunks(64, 0L));
        assertEquals(Double.POSITIVE_INFINITY, LandPace.chunks(64, LandPace.FREE));
        assertEquals(64.0, LandPace.chunks(64, 50 * MS), 1.0E-9);
        assertEquals(16.0, LandPace.chunks(64, 100 * MS), 1.0E-9);
        assertEquals(1.0, LandPace.chunks(64, 60_000 * MS), "never none at all");
    }

    @Test
    public void aSingleLongTickChangesNothing() {
        assertEquals(0L, LandPace.middle(new long[5], 0));
        assertEquals(20 * MS, LandPace.middle(new long[] {20 * MS, 500 * MS, 21 * MS, 20 * MS, 19 * MS}, 5));
        assertEquals(20 * MS, LandPace.middle(new long[] {500 * MS, 20 * MS, 10 * MS, 0L, 0L}, 3), "only those that there were");
        assertEquals(80 * MS, LandPace.middle(new long[] {80 * MS, 90 * MS, 21 * MS, 20 * MS, 81 * MS}, 77));
    }

    @Test
    public void whatComesBetweenTwoTicksCountsIfItMakesTheNextOneLate() {
        assertEquals(20 * MS, LandPace.length(20 * MS, 50 * MS));
        assertEquals(20 * MS, LandPace.length(20 * MS, 66 * MS), "slept too long");
        assertEquals(20 * MS, LandPace.length(20 * MS, 20 * MS), "catching up");
        assertEquals(45 * MS, LandPace.length(45 * MS, 50 * MS));
        assertEquals(85 * MS, LandPace.length(70 * MS, 85 * MS));
    }

    /** Ticks of 100 ms: 16 of 64 chunks for all players together, the same for each of them. */
    @Test
    public void everybodyGetsTheSame() {
        final LandPace pace = new LandPace(64, 2);
        final List<LandPace.Turn> players = players(pace, 100);
        final int[] got = new int[100];
        for (int tick = 1; tick <= 1001; ++tick) {
            pace.begin(100 * MS);
            int all = 0;
            for (int i = 0; i < 100; ++i) {
                while (players.get(i).takesFar(tick, 1)) {
                    if (tick == 1) break; // nobody has asked before, so nobody is held back yet
                    ++got[i];
                    ++all;
                }
            }
            assertTrue(all <= 40, "in one tick: " + all);
        }
        for (final int chunks : got) {
            assertTrue(chunks >= 159 && chunks <= 162, "160 expected, not " + chunks);
        }
    }

    @Test
    public void aFewPlayersMayHaveAllAtOnce() {
        final LandPace pace = new LandPace(64, 2);
        final List<LandPace.Turn> players = players(pace, LandPace.LEAST);
        for (int tick = 1; tick < 5; ++tick) {
            pace.begin(200 * MS);
            for (int i = 0; i < LandPace.LEAST - 1; ++i) {
                for (int chunk = 0; chunk < 400; ++chunk) {
                    assertTrue(players.get(i).takesFar(tick, 1));
                }
            }
        }
        // with one more it is over in the next tick
        pace.begin(200 * MS);
        players.forEach(player -> player.takesFar(5, 1));
        pace.begin(200 * MS);
        int all = 0;
        for (final LandPace.Turn player : players) {
            while (player.takesFar(6, 1)) {
                ++all;
            }
        }
        assertTrue(all <= 2 * LandPace.LEAST, "4 for all, and what they had saved: " + all);
    }

    /** The world is not even asked for it. */
    @Test
    public void theLandNextToThePlayerIsFree() {
        final LandPace pace = new LandPace(64, 2);
        final List<LandPace.Turn> players = players(pace, 100);
        pace.begin(1_000 * MS);
        players.forEach(player -> player.takesFar(1, 1));
        pace.begin(1_000 * MS);
        for (final LandPace.Turn player : players) {
            for (int chunk = 0; chunk < 25; ++chunk) {
                assertTrue(player.takes(null, 0, 0, chunk % 3, false));
            }
        }
        assertFalse(players.get(0).takesFar(2, 1) && players.get(0).takesFar(2, 1), "but not what is further away");
    }

    /** Who has all of his land gets twice as much of what begins to tick. */
    @Test
    public void moreForThoseWhoHaveTheirLand() {
        final LandPace pace = new LandPace(200, 2);
        final List<LandPace.Turn> players = players(pace, 10);
        final int[] got = new int[2];
        for (int tick = 1; tick <= 101; ++tick) {
            pace.begin(100 * MS);
            for (int i = 0; i < 10; ++i) {
                while (players.get(i).takesFar(tick, i % 2 + 1) && tick > 1) {
                    ++got[i % 2];
                }
            }
        }
        assertEquals(2_500, got[0], 10, "5 in each of 100 ticks for each of 5 players");
        assertEquals(5_000, got[1], 10, "twice as many");
    }

    /** Who had nothing to ask for while the others waited does not get more for it later. */
    @Test
    public void nothingIsSavedUpWhileNobodyAsks() {
        final LandPace pace = new LandPace(5_000, 2);
        final List<LandPace.Turn> players = players(pace, 10);
        for (int tick = 1; tick < 100; ++tick) {
            pace.begin(50 * MS);
            for (final LandPace.Turn player : players) {
                player.takesFar(tick, 1); // one of 500
            }
        }
        pace.begin(50 * MS);
        int got = 0;
        while (players.get(0).takesFar(100, 1)) {
            ++got;
        }
        assertTrue(got <= 501, "got " + got);
    }

    private static List<LandPace.Turn> players(final LandPace pace, final int count) {
        final List<LandPace.Turn> players = new ArrayList<>();
        for (int i = 0; i < count; ++i) {
            players.add(new LandPace.Turn(pace, i));
        }
        return players;
    }
}
