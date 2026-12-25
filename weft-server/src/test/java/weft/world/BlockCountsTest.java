package weft.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.shorts.ShortArrayList;
import java.util.SplittableRandom;
import net.minecraft.util.SimpleBitStorage;
import org.junit.jupiter.api.Test;

/** Random storages, counted here and with the lists of Paper. */
class BlockCountsTest {

    @Test
    void sameNumbersPlacesAndOrderAsTheLists() {
        final SplittableRandom random = new SplittableRandom(11L);
        for (int round = 0; round < 4_000; ++round) {
            final int bits = 1 + random.nextInt(8);
            final int kinds = 1 + random.nextInt(1 << bits);
            final int run = 1 + random.nextInt(random.nextBoolean() ? 3 : 200);
            final int[] values = new int[4096];
            for (int i = 0; i < values.length; ++i) {
                values[i] = i > 0 && random.nextInt(run) != 0 ? values[i - 1] : random.nextInt(kinds);
            }
            final SimpleBitStorage storage = new SimpleBitStorage(bits, values.length, values);
            if (random.nextBoolean() && 64 % bits != 0) { // bits that belong to no number say nothing
                final long[] words = storage.getRaw();
                for (int i = 0; i < words.length; ++i) {
                    words[i] |= random.nextLong() << 64 / bits * bits;
                }
            }
            final BlockCounts counts = BlockCounts.of(storage);
            final var lists = storage.moonrise$countEntries();
            assertEquals(lists.size(), counts.known());
            final int[] some = new int[counts.known()];
            int length = 0;
            for (int i = 0; i < counts.known(); ++i) {
                final int id = counts.id(i);
                assertEquals(lists.get(id).size(), counts.count(id));
                assertArrayEquals(lists.get(id).toShortArray(), counts.places(id));
                if (random.nextInt(4) == 0) {
                    some[length++] = id;
                }
            }
            final int[] order = counts.inPapersOrder(some, length);
            int at = 0;
            for (final var iterator = lists.int2ObjectEntrySet().fastIterator(); iterator.hasNext(); ) {
                final Int2ObjectMap.Entry<ShortArrayList> entry = iterator.next();
                for (int i = 0; i < length; ++i) {
                    if (some[i] == entry.getIntKey()) {
                        assertEquals(entry.getIntKey(), order[at++]);
                    }
                }
            }
            assertEquals(length, at);
        }
    }
}
