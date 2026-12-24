package weft.worldgen;

import net.minecraft.world.level.levelgen.Beardifier;

/**
 * What the pieces and junctions of structures add to the density, for the blocks of a cell at once. The same terms as in {@link Beardifier} in the same
 * order: a piece out of reach adds exactly 0.0 there, so it may be left out.
 */
public final class Beards {

    /** Numbers per piece or junction. */
    public static final int SIZE = 14;
    public static final int KIND = 0, MIN_X = 1, MIN_Z = 2, MAX_X = 3, MAX_Z = 4, GROUND = 5, MIN_Y = 6, MAX_Y = 7;
    /** The first and the last block it can change: min x, y, z, max x, y, z. */
    public static final int BOUNDS = 8;
    public static final int NONE = 0, BURY = 1, THIN = 2, BOX = 3, ENCAPSULATE = 4, JUNCTION = 5;

    /** Items near a column of cells, in their order. */
    public static final class List {
        int[] at = new int[16];
        public double low, high;
    }

    /** getBeardContribution for a height equal to its y, which is all that thin beards and junctions ask for: |x|, |z| up to 12, y from -12 to 11. */
    private static final double[] THIN_BEARD = new double[13 * 13 * 24];
    private static final double[] JUNCTION_BEARD = new double[13 * 13 * 24];
    static {
        for (int x = 0; x <= 12; ++x) {
            for (int z = 0; z <= 12; ++z) {
                for (int y = -12; y < 12; ++y) {
                    final double beard = Beardifier.weft$contribution(-x, y, -z, y);
                    THIN_BEARD[(x * 13 + z) * 24 + y + 12] = beard * 0.8;
                    JUNCTION_BEARD[(x * 13 + z) * 24 + y + 12] = beard * 0.4;
                }
            }
        }
    }

    private Beards() {
    }

    public static int column(final int[] items, final int x0, final int z0, final List near) {
        int count = 0;
        for (int at = 0; at < items.length; at += SIZE) {
            if (x0 + 3 >= items[at + BOUNDS] && x0 <= items[at + BOUNDS + 3] && z0 + 3 >= items[at + BOUNDS + 2] && z0 <= items[at + BOUNDS + 5]) {
                if (count == near.at.length) {
                    near.at = java.util.Arrays.copyOf(near.at, count * 2);
                }
                near.at[count++] = at;
            }
        }
        return count;
    }

    /** Per smallest |x| and |z| of a cell and its lowest block (y + 19): the most that a beard without its weight adds and takes away in the 8 layers. */
    private static final double[] MOST_UP = new double[13 * 13 * 31];
    private static final double[] MOST_DOWN = new double[13 * 13 * 31];
    /** e ^ (-i / 16), which the kernel of the beards does not exceed at a squared distance of i. */
    private static final double[] FADE = new double[12 * 12 * 3 + 1];
    static {
        for (int x = 12; x >= 0; --x) {
            for (int z = 12; z >= 0; --z) {
                for (int from = -19; from < 12; ++from) {
                    final int right = ((x + 1) * 13 + z) * 31 + from + 19;
                    final int below = (x * 13 + z + 1) * 31 + from + 19;
                    double up = Math.max(x == 12 ? 0.0 : MOST_UP[right], z == 12 ? 0.0 : MOST_UP[below]);
                    double down = Math.max(x == 12 ? 0.0 : MOST_DOWN[right], z == 12 ? 0.0 : MOST_DOWN[below]);
                    for (int y = Math.max(-12, from); y < Math.min(12, from + 8); ++y) {
                        final double beard = Beardifier.weft$contribution(-x, y, -z, y);
                        up = Math.max(up, beard);
                        down = Math.max(down, -beard);
                    }
                    MOST_UP[(x * 13 + z) * 31 + from + 19] = up;
                    MOST_DOWN[(x * 13 + z) * 31 + from + 19] = down;
                }
            }
        }
        for (int i = 0; i < FADE.length; ++i) {
            FADE[i] = Math.exp(-i / 16.0);
        }
    }

    /** Sets low and high of the list: the sum of all items lies between them at every block of the cell, but for rounding. False if nothing reaches it. */
    public static boolean bound(final int[] items, final List near, final int count, final int x0, final int y0, final int z0) {
        double low = 0.0;
        double high = 0.0;
        boolean some = false;
        for (int n = 0; n < count; ++n) {
            final int at = near.at[n];
            if (y0 + 7 < items[at + BOUNDS + 1] || y0 > items[at + BOUNDS + 4]) {
                continue;
            }
            some = true;
            final int kind = items[at];
            final int minX = items[at + MIN_X];
            final int minZ = items[at + MIN_Z];
            final int maxX = kind == JUNCTION ? minX : items[at + MAX_X];
            final int maxZ = kind == JUNCTION ? minZ : items[at + MAX_Z];
            final int dx = Math.max(0, Math.max(minX - x0 - 3, x0 - maxX));
            final int dz = Math.max(0, Math.max(minZ - z0 - 3, z0 - maxZ));
            if (dx > 12 || dz > 12) {
                continue;
            }
            final int ground = items[at + GROUND];
            switch (kind) {
                case THIN, JUNCTION -> {
                    final int from = y0 - ground;
                    if (from >= -19 && from < 12) {
                        final double weight = kind == THIN ? 0.8 : 0.4;
                        low -= MOST_DOWN[(dx * 13 + dz) * 31 + from + 19] * weight;
                        high += MOST_UP[(dx * 13 + dz) * 31 + from + 19] * weight;
                    }
                }
                case BOX -> {
                    // half the square root of 2, a little more because of the fast root, times 0.8; up below the ground and down above it
                    final int dy = Math.max(0, Math.max(ground - y0 - 7, y0 - items[at + MAX_Y]));
                    if (dy <= 12) {
                        final double most = 0.58 * FADE[dx * dx + dz * dz + dy * dy];
                        low -= y0 + 7 >= ground ? most : 0.0;
                        high += y0 < ground ? most : 0.0;
                    }
                }
                case BURY -> {
                    final int dy = Math.max(0, Math.max(ground - y0 - 7, y0 - ground));
                    high += Math.max(0.0, 1.0 - Math.sqrt(dx * dx + dz * dz + dy * dy * 0.25) / 6.0);
                }
                case ENCAPSULATE -> {
                    final int minY = items[at + MIN_Y];
                    final int maxY = items[at + MAX_Y];
                    final int dy = Math.max(0, Math.max(minY - y0 - 7, y0 - maxY));
                    high += 0.8 * Math.max(0.0, 1.0 - Math.sqrt(dx * dx + dz * dz + dy * dy) / 12.0);
                    final int farX = Math.max(0, Math.max(minX - x0, x0 + 3 - maxX));
                    final int farZ = Math.max(0, Math.max(minZ - z0, z0 + 3 - maxZ));
                    final int farY = Math.max(0, Math.max(minY - y0, y0 + 7 - maxY));
                    low += 0.8 * Math.max(0.0, 1.0 - Math.sqrt(farX * farX + farZ * farZ + farY * farY) / 12.0);
                }
                default -> {
                }
            }
        }
        near.low = low;
        near.high = high;
        return some;
    }

    /** Adds the sum of all items to the density of the 128 blocks of a cell, order y down, x, z. */
    public static void add(final int[] items, final List near, final int count, final int x0, final int y0, final int z0, final double[] sum, final double[] density) {
        java.util.Arrays.fill(sum, 0.0); // here by column, then from below
        for (int n = 0; n < count; ++n) {
            final int at = near.at[n];
            if (y0 + 7 < items[at + BOUNDS + 1] || y0 > items[at + BOUNDS + 4]) {
                continue;
            }
            final int kind = items[at];
            final int minX = items[at + MIN_X];
            final int minZ = items[at + MIN_Z];
            final int maxX = items[at + MAX_X];
            final int maxZ = items[at + MAX_Z];
            final int ground = items[at + GROUND];
            final int minY = items[at + MIN_Y];
            final int maxY = items[at + MAX_Y];
            final int from = Math.max(0, ground - 12 - y0); // for the kinds that end 12 blocks above and below
            final int to = Math.min(8, ground + 12 - y0);
            for (int column = 0; column < 16; ++column) {
                final int x = x0 + (column >> 2);
                final int z = z0 + (column & 3);
                final int dx;
                final int dz;
                if (kind == JUNCTION) {
                    dx = x - minX;
                    dz = z - minZ;
                    if (dx < -12 || dx >= 12 || dz < -12 || dz >= 12) {
                        continue;
                    }
                } else {
                    dx = Math.max(0, Math.max(minX - x, x - maxX));
                    dz = Math.max(0, Math.max(minZ - z, z - maxZ));
                    if (dx > 12 || dz > 12) {
                        continue;
                    }
                }
                switch (kind) {
                    case BURY -> {
                        for (int q = column << 3, y = y0; y < y0 + 8; ++q, ++y) {
                            final int far = (dx * dx + dz * dz) * 4 + (y - ground) * (y - ground);
                            if (far <= 144) {
                                sum[q] += BURY_BEARD[far];
                            }
                        }
                    }
                    case ENCAPSULATE -> {
                        for (int q = column << 3, y = y0; y < y0 + 8; ++q, ++y) {
                            final int dy = Math.max(0, Math.max(minY - y, y - maxY));
                            final int far = dx * dx + dz * dz + dy * dy;
                            if (far <= 144) {
                                sum[q] += ENCAPSULATE_BEARD[far];
                            }
                        }
                    }
                    case THIN, JUNCTION -> {
                        if (dx == 12 || dz == 12) {
                            continue;
                        }
                        final int first = (Math.abs(dx) * 13 + Math.abs(dz)) * 24 + 12 - ground;
                        final double[] beard = kind == THIN ? THIN_BEARD : JUNCTION_BEARD;
                        final int last = (column << 3) + to;
                        for (int q = (column << 3) + from, at2 = first + y0 + from; q < last; ++q, ++at2) {
                            sum[q] += beard[at2];
                        }
                    }
                    case BOX -> {
                        if (dx == 12 || dz == 12) {
                            continue;
                        }
                        for (int q = column << 3, y = y0; y < y0 + 8; ++q, ++y) {
                            sum[q] += Beardifier.weft$contribution(dx, Math.max(0, Math.max(ground - y, y - maxY)), dz, y - ground) * 0.8;
                        }
                    }
                    default -> {
                    }
                }
            }
        }
        for (int q = 0; q < 128; ++q) {
            density[q] += sum[(q & 15) << 3 | 7 - (q >> 4)];
        }
    }

    /** getBuryContribution at a squared distance of i / 4, which is exact in the original too, so the distance is all it depends on. Nothing beyond 6 blocks. */
    private static final double[] BURY_BEARD = new double[145];
    private static final double[] ENCAPSULATE_BEARD = new double[145];
    static {
        for (int i = 0; i <= 144; ++i) {
            final double t = Math.sqrt(i / 4.0) / 6.0;
            BURY_BEARD[i] = 1.0 + t * (0.0 - 1.0);
            ENCAPSULATE_BEARD[i] = BURY_BEARD[i] * 0.8;
        }
    }
}
