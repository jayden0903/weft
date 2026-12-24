package weft.world;

import ca.spottedleaf.moonrise.common.list.ShortList;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** The list of the blocks of a section that tick, whose map is made with the first entry. */
class TickingListTest {

    @Test
    void nothingInIt() {
        final ShortList list = new ShortList();
        assertEquals(0, list.size());
        assertFalse(list.remove((short)5));
        list.clear();
        assertEquals(0, list.size());
    }

    /** Random ticks pick by index, so the order counts too. */
    @Test
    void sameOrderAsAListThatMovesTheLastEntryIntoTheGap() {
        final Random random = new Random(7);
        final ShortList list = new ShortList();
        final List<Short> model = new ArrayList<>();
        for (int i = 0; i < 20_000; ++i) {
            final short value = (short)random.nextInt(300);
            if (random.nextInt(5_000) == 0) {
                list.clear();
                model.clear();
            } else if (random.nextBoolean()) {
                assertEquals(!model.contains(value), list.add(value));
                if (!model.contains(value)) model.add(value);
            } else {
                final int at = model.indexOf(value);
                assertEquals(at >= 0, list.remove(value));
                if (at >= 0) {
                    final Short last = model.remove(model.size() - 1);
                    if (at < model.size()) model.set(at, last);
                }
            }
            assertEquals(model.size(), list.size());
            for (int j = 0; j < model.size(); ++j) {
                assertEquals(model.get(j).shortValue(), list.getRaw(j));
            }
        }
    }
}
