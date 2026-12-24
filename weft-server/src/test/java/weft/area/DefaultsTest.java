package weft.area;

import org.junit.jupiter.api.Test;
import weft.team.Team;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

public class DefaultsTest {

    /** Whatever the machine has: who sets no option gets one thread and Paper's order. */
    @Test
    public void withoutAnOptionOneThreadRunsTheTick() {
        assumeTrue(System.getProperty("weft.areas") == null && System.getProperty("weft.team") == null, "somebody has set an option");
        assertEquals(false, Areas.ENABLED);
        assertEquals(false, Team.SWITCH.enabled());
    }

    @Test
    public void helpersForEverySize() {
        final int[] expected = {0, 1, 2, 2, 3, 3, 3, 3, 5};
        for (int cores = 1; cores <= expected.length; ++cores) {
            assertEquals(expected[cores - 1], Defaults.helpers(cores), cores + " processors");
        }
        assertEquals(5, Defaults.helpers(64));
    }
}
