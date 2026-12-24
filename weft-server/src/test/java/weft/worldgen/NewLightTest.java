package weft.worldgen;

import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Rows and columns of light against one block after the other, and the ways that are left out against the heights of the columns. */
class NewLightTest {

    private final SplittableRandom random = new SplittableRandom(7L);

    private static int level(final byte[] levels, final int x, final int y, final int z) {
        final int index = x | z << 4 | y << 8;
        return levels[index >>> 1] >>> ((index & 1) << 2) & 15;
    }

    @Test
    void darkRowsAndColumns() {
        for (int round = 0; round < 2_000; ++round) {
            final byte[] levels = new byte[2048];
            for (int lit = this.random.nextInt(40); lit > 0; --lit) {
                levels[this.random.nextInt(2048)] = (byte) (1 << this.random.nextInt(8));
            }
            for (final boolean alongX : new boolean[] {true, false}) {
                for (final boolean last : new boolean[] {true, false}) {
                    int expected = 0;
                    for (int y = 0; y < 16; ++y) {
                        boolean dark = true;
                        for (int i = 0; i < 16; ++i) {
                            for (int layer = last ? 14 : 0; layer < (last ? 16 : 2); ++layer) {
                                dark &= (alongX ? level(levels, layer, y, i) : level(levels, i, y, layer)) == 0;
                            }
                        }
                        expected |= dark ? 1 << y : 0;
                    }
                    assertEquals(expected, NewLight.darkRows(levels, alongX, last));
                }
            }
            final int x = this.random.nextInt(16);
            final int z = this.random.nextInt(16);
            int expected = 0;
            for (int y = 0; y < 16; ++y) {
                expected |= level(levels, x, y, z) == 0 ? 1 << y : 0;
            }
            assertEquals(expected, NewLight.darkColumn(levels, x, z));
        }
        assertEquals(0xFFFF, NewLight.darkRows(null, true, true));
        assertEquals(0xFFFF, NewLight.darkColumn(null, 3, 4));
    }

    @Test
    void onlyWaysIntoTheShadowAreLeft() {
        final int[][] directions = {{1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {0, 1, 0}, {0, -1, 0}};
        for (int round = 0; round < 300; ++round) {
            final int chunkX = this.random.nextInt(-100, 100) << 4;
            final int chunkZ = this.random.nextInt(-100, 100) << 4;
            final int offsetX = 31 - (chunkX + 7);
            final int offsetZ = 31 - (chunkZ + 7);
            final int offsetY = 80;
            final int[] lit = new int[256];
            final int top = 100;
            int count = 0;
            for (int i = 0; i < 256; ++i) {
                lit[i] = this.random.nextInt(-64, top);
                count += top - lit[i];
            }
            final long[] queue = new long[count + 1];
            queue[0] = 42L; // from before
            int at = 1;
            for (int i = 0; i < 256; ++i) {
                for (int y = top - 1; y >= lit[i]; --y) {
                    queue[at++] = (long) (chunkX + (i & 15) + offsetX) | (long) (chunkZ + (i >> 4) + offsetZ) << 6 | (long) (y + offsetY) << 12 | 15L << 28 | 0b101111L << 32;
                }
            }
            final long[] all = queue.clone();
            final int length = NewLight.thin(queue, 1, at, lit, offsetX, offsetY, offsetZ);
            assertEquals(42L, queue[0]);
            int next = 1;
            for (int i = 1; i < at; ++i) {
                final int x = ((int) all[i] & 63) - offsetX - chunkX;
                final int z = ((int) all[i] >>> 6 & 63) - offsetZ - chunkZ;
                final int y = ((int) all[i] >>> 12 & 0xFFFF) - offsetY;
                long left = 0L;
                for (int direction = 0; direction < 6; ++direction) {
                    final int toX = x + directions[direction][0];
                    final int toZ = z + directions[direction][2];
                    final boolean outside = ((toX | toZ) & ~15) != 0;
                    if ((all[i] >>> 32 + direction & 1L) != 0L && (outside || y + directions[direction][1] < lit[toX | toZ << 4])) {
                        left |= 1L << 32 + direction;
                    }
                }
                if (left != 0L) {
                    assertEquals(all[i] & (1L << 32) - 1L | left, queue[next++]);
                }
            }
            assertEquals(next, length);
        }
    }
}
