package weft.team;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class PlayerCallsTest {

    /** Players in a row, one block wide, at these places. @return who waits if the player with this number calls a plugin */
    private static boolean[] waits(final int calls, final double... places) {
        final double[] boxes = new double[places.length * PlayerPlan.BOX];
        for (int i = 0; i < places.length; ++i) {
            final int at = i * PlayerPlan.BOX;
            boxes[at] = places[i] - 0.5;
            boxes[at + 1] = places[i] + 0.5;
            boxes[at + 3] = boxes[at + 5] = 1.0;
        }
        final boolean[] later = new boolean[places.length];
        final int[] queue = new int[places.length];
        later[calls] = true;
        queue[0] = calls;
        final int count = PlayerCalls.addBehind(boxes, later, queue, 1);
        int found = 0;
        for (final boolean one : later) {
            found += one ? 1 : 0;
        }
        assertEquals(found, count);
        return later;
    }

    @Test
    void whoIsFarAwayStaysInTheTeam() {
        assertArrayEquals(new boolean[] {true, false, false}, waits(0, 0.0, 5.0, 10.0));
    }

    @Test
    void whoComesAfterHimAndIsNearWaits() {
        assertArrayEquals(new boolean[] {false, true, true, false}, waits(1, 0.5, 0.0, 0.8, 9.0)); // the first one is near too, but has had his turn before
    }

    @Test
    void whoIsNearSomebodyWhoWaitsWaitsToo() {
        assertArrayEquals(new boolean[] {true, true, true, true}, waits(0, 0.0, 0.8, 1.6, 2.4));
        assertArrayEquals(new boolean[] {true, false, true, true}, waits(0, 0.0, 1.6, 0.8, 1.7)); // number 1 is near number 2, but comes before him
    }
}
