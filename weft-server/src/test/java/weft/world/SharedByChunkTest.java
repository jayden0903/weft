package weft.world;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class SharedByChunkTest {

    @Test
    void isAMapLikeAnyOther() {
        final Long2ObjectMap<Object> known = new Long2ObjectOpenHashMap<>();
        final SharedByChunk<Object> map = new SharedByChunk<>();
        final Random random = new Random(1L);
        for (int i = 0; i < 100_000; ++i) {
            final long chunk = chunk(random.nextInt(64) - 32, random.nextInt(64) - 32);
            if (random.nextInt(3) == 0) {
                assertEquals(known.remove(chunk), map.remove(chunk));
            } else {
                final Object value = new Object();
                assertEquals(known.put(chunk, value), map.put(chunk, value));
            }
            assertEquals(known.get(chunk), map.get(chunk));
            assertEquals(known.size(), map.size());
        }
        assertEquals(known, map);
        assertEquals(known.values().size(), map.values().stream().filter(known::containsValue).count());
        map.clear();
        assertEquals(0, map.values().size());
    }

    /** What went wrong in beta 4: chunks came while an area far away looked up its own. */
    @Test
    void whatStaysIsAlwaysFoundWhileOthersComeAndGo() throws InterruptedException {
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        for (int round = 0; round < 20; ++round) {
            final SharedByChunk<Object> map = new SharedByChunk<>();
            final Object[] mine = new Object[500];
            for (int i = 0; i < mine.length; ++i) {
                map.put(chunk(i, -7), mine[i] = new Object());
            }
            final Thread[] readers = new Thread[2];
            final boolean[] over = new boolean[1];
            for (int r = 0; r < readers.length; ++r) {
                readers[r] = new Thread(() -> {
                    try {
                        for (int i = 0; !read(over); i = (i + 1) % mine.length) {
                            assertEquals(mine[i], map.get(chunk(i, -7)));
                        }
                    } catch (final Throwable thrown) {
                        failure.set(thrown);
                    }
                });
                readers[r].start();
            }
            for (int i = 0; i < 30_000; ++i) {
                map.put(chunk(i, 9), over);
                if (i >= 5_000 && (i & 1) == 0) {
                    map.remove(chunk(i - 5_000, 9));
                }
            }
            synchronized (over) {
                over[0] = true;
            }
            for (final Thread reader : readers) {
                reader.join();
            }
        }
        assertNull(failure.get(), () -> String.valueOf(failure.get()));
    }

    /** As {@code ChunkPos.asLong}, which cannot be used before the game has been started. */
    private static long chunk(final int x, final int z) {
        return x & 0xFFFFFFFFL | (z & 0xFFFFFFFFL) << 32;
    }

    private static boolean read(final boolean[] over) {
        synchronized (over) {
            return over[0];
        }
    }
}
