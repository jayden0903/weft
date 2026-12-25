package weft.area;

import org.junit.jupiter.api.Test;
import weft.team.Team;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
        final int[] first = {0, 1, 2, 2, 3, 3, 3, 3, 3};
        final int[] most = {0, 1, 2, 2, 3, 3, 3, 5, 5};
        for (int cores = 1; cores <= first.length; ++cores) {
            assertEquals(first[cores - 1], Defaults.helpers(cores), cores + " processors");
            assertEquals(most[cores - 1], Defaults.most(cores), cores + " processors");
            assertEquals(cores >= 4, Defaults.parallel(cores), cores + " processors");
            final int[] numbers = Defaults.numbers(cores);
            assertEquals(0, numbers[0]);
            assertEquals(most[cores - 1], numbers[numbers.length - 1]);
            assertTrue(java.util.Arrays.binarySearch(numbers, first[cores - 1]) >= 0, cores + " processors");
        }
        assertEquals(5, Defaults.most(64));
        assertArrayEquals(new int[]{0, 1, 3, 5}, Defaults.numbers(8));
        assertArrayEquals(new int[]{0, 1, 2}, Defaults.numbers(4));
    }
}
