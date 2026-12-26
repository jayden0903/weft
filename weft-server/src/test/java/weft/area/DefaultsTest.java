package weft.area;

import org.junit.jupiter.api.Test;
import weft.team.Team;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

public class DefaultsTest {

    /** Who sets no option gets several threads where there are processors for them, else one thread and Paper's order. */
    @Test
    public void withoutAnOptionTheProcessorsDecide() {
        assumeTrue(System.getProperty("weft.areas") == null && System.getProperty("weft.team") == null && System.getProperty("weft.all") == null, "somebody has set an option");
        assertEquals(Defaults.parallel(Defaults.CORES), Areas.ENABLED);
        assertEquals(Defaults.parallel(Defaults.CORES), Team.SWITCH.enabled());
    }

    @Test
    public void helpersForEverySize() {
        final int[] helpers = {0, 1, 2, 2, 3, 3, 3, 5, 5};
        final int[] team = {2, 2, 2, 3, 4, 4, 4, 4, 4};
        for (int cores = 1; cores <= helpers.length; ++cores) {
            assertEquals(helpers[cores - 1], Defaults.helpers(cores), cores + " processors");
            assertEquals(team[cores - 1], Defaults.team(cores), cores + " processors");
            assertEquals(cores >= 4, Defaults.parallel(cores), cores + " processors");
        }
        assertEquals(5, Defaults.helpers(64));
        assertEquals(4, Defaults.team(64));
    }
}
