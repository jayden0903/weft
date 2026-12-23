package weft.entity;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class DistanceClockTest {

    /** A mob that stands still, and what it knows. */
    private static final class Watcher {
        final double[] place = new double[3];
        double since = Double.NEGATIVE_INFINITY;
        float distance;

        /** Whether every player must still be farther away than this. */
        boolean isBeyond(final DistanceClock clock, final double limit) {
            return this.distance - (clock.now() - this.since + DistanceClock.SLACK) > limit;
        }

        /** Whether the player who was the nearest must still be within this. */
        boolean isWithin(final DistanceClock clock, final double limit) {
            return this.distance + (clock.now() - this.since + DistanceClock.SLACK) <= limit;
        }
    }

    private static double distance(final double[] a, final double[] b) {
        return Math.sqrt((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2]));
    }

    private static double nearest(final double[][] players, final double[] place) {
        double nearest = Double.POSITIVE_INFINITY;
        for (final double[] player : players) {
            nearest = Math.min(nearest, distance(player, place));
        }
        return nearest;
    }

    /** @return wrong conclusions, and how many were drawn at all */
    private static int[] simulate(final boolean keepsNow, final long seed) {
        final SplittableRandom random = new SplittableRandom(seed);
        final DistanceClock clock = new DistanceClock();
        final double[][] players = new double[6][3];
        final Watcher[] watchers = new Watcher[200];
        for (int i = 0; i < watchers.length; ++i) {
            watchers[i] = new Watcher();
            for (int axis = 0; axis < 3; ++axis) {
                watchers[i].place[axis] = random.nextDouble(-200.0, 200.0);
            }
        }
        clock.reset(players.length);
        int wrong = 0;
        int drawn = 0;
        for (int tick = 0; tick < 3000; ++tick) {
            clock.nextInterval();
            for (int event = 0; event < 60; ++event) {
                if (random.nextInt(4) == 0) {
                    final int player = random.nextInt(players.length);
                    final double[] to = players[player].clone();
                    final double reach = random.nextInt(500) == 0 ? 300.0 : random.nextInt(20) == 0 ? 8.0 : 0.3;
                    for (int axis = 0; axis < 3; ++axis) {
                        to[axis] = Math.clamp(to[axis] + random.nextDouble(-reach, reach), -200.0, 200.0);
                    }
                    clock.moved(player, distance(players[player], to));
                    players[player] = to;
                    continue;
                }
                final Watcher watcher = watchers[random.nextInt(watchers.length)];
                final double limit = random.nextInt(4) == 0 ? 128.0 : 32.0;
                final double nearest = nearest(players, watcher.place);
                if (watcher.isBeyond(clock, limit)) {
                    ++drawn;
                    wrong += nearest > limit ? 0 : 1;
                } else if (watcher.isWithin(clock, limit)) {
                    ++drawn;
                    wrong += nearest <= limit ? 0 : 1;
                } else {
                    watcher.since = keepsNow ? clock.now() : clock.start();
                    watcher.distance = (float) nearest;
                }
            }
        }
        return new int[] {wrong, drawn};
    }

    @Test
    void conclusionsHold() {
        for (long seed = 0; seed < 20; ++seed) {
            final int[] result = simulate(false, seed);
            assertTrue(result[0] == 0, "seed " + seed + ": " + result[0] + " of " + result[1] + " are wrong");
            assertTrue(result[1] > 50_000, "only " + result[1] + " conclusions without a search");
        }
    }

    /** The mistake that the class is about. The simulation has to find it. */
    @Test
    void theCurrentTimeIsNotEnough() {
        int wrong = 0;
        for (long seed = 0; seed < 20; ++seed) {
            wrong += simulate(true, seed)[0];
        }
        assertTrue(wrong > 0);
    }

    @Test
    void aSecondPlayerWhoMovesLaterInTheTickCounts() {
        final DistanceClock clock = new DistanceClock();
        clock.reset(2);
        clock.nextInterval();
        clock.moved(0, 5.0);
        final double start = clock.start();
        clock.moved(1, 5.0);
        assertTrue(clock.now() - start >= 5.0);
    }

    @Test
    void nothingHoldsAfterAReset() {
        final DistanceClock clock = new DistanceClock();
        clock.reset(1);
        final Watcher watcher = new Watcher();
        watcher.since = clock.start();
        watcher.distance = (float) DistanceClock.RESET;
        assertTrue(watcher.isBeyond(clock, 128.0));
        clock.reset(2);
        assertFalse(watcher.isBeyond(clock, 0.0));
        watcher.since = clock.start();
        assertTrue(watcher.isBeyond(clock, 128.0));
        clock.moved(1, Double.NaN);
        assertFalse(watcher.isBeyond(clock, 0.0));
        watcher.since = clock.start();
        clock.moved(1, Double.POSITIVE_INFINITY);
        assertFalse(watcher.isBeyond(clock, 0.0));
        watcher.since = clock.start();
        clock.moved(0, 1.0);
        assertTrue(watcher.isBeyond(clock, 4000.0));
    }

    @Test
    void smallStepsAreNotLostWhenTheClockIsOld() {
        final DistanceClock clock = new DistanceClock();
        clock.reset(1);
        while (clock.now() + DistanceClock.RESET < 0x1p36) {
            clock.reset(1);
        }
        final double start = clock.start();
        for (int tick = 0; tick < 1_000_000; ++tick) {
            clock.nextInterval();
            clock.moved(0, 1.0E-6);
        }
        assertTrue(clock.now() - start >= 1.0);
        clock.reset(1);
        clock.reset(1);
        assertTrue(Double.isNaN(clock.start()), "too old: no answers any more");
    }
}
