package weft.spawn;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import weft.world.CellMasks;
import weft.world.Hazard;

/**
 * How likely it is that a spawn attempt in a chunk gets past its start position. Paper draws a column of the chunk and a height
 * from the bottom of the world up to one block above the surface, and most of these positions are solid rock or at a height
 * where nothing of the category can spawn. The chance is counted here for all positions at once.
 *
 * <p>The numbers belong to the copy of the solid cells next to them and to the surface of the chunk. The sections and
 * {@code LevelChunk.setBlockState} report when one of these cells gets an opening or the surface changes, see
 * {@code LevelChunk.weft$startsChanged}. A new solid cell is not reported: then some starts end a little later.</p>
 *
 * @param version of the {@link SpawnTables}
 * @param risks   per {@link #NUMBERS}, as the risk of one roll in {@link Hazard}
 * @param chances per section, that an attempt starts in the section and gets past its start, without a limit of the height. The
 *                last one is for the layer above the world.
 * @param solid   the cells of each section in which no attempt starts, bits as in {@link CellMasks}
 */
public record SpawnStarts(int version, double[] risks, double[] chances, long[] solid) {

    private static final MobCategory[] CATEGORIES = MobCategory.values();

    /** One number per mob category. The place of MISC, which never spawns, is for a category without a limit of the height. */
    public static final int ANY_HEIGHT = MobCategory.MISC.ordinal();
    public static final int NUMBERS = CATEGORIES.length;

    /** Whether an attempt goes on at this position of the chunk, for a category that can spawn from minY to maxY. */
    boolean isOpen(final ServerLevel level, final int x, final int y, final int z, final int minY, final int maxY, final long layers) {
        if (y <= level.getMinY() || y < minY || y > maxY) {
            return false;
        }
        final int section = (y >> 4) - level.getMinSectionY();
        if (!SpawnLayers.has(layers, section)) {
            return false;
        }
        return section >= this.solid.length || (this.solid[section] & CellMasks.bit(x, y & 15, z)) == 0L; // it can be one above the world
    }

    /** Computes the numbers. The arrays are for one thread. */
    static final class Counter {

        private final ServerLevel level;
        /** Per column of cells and layer of cells: how many heights below the layer are open. */
        private final int[][] openBelow;
        // the ranges of heights, counted from the bottom of the world, the upper end is exclusive
        private final int[] from = new int[NUMBERS];
        private final int[] to = new int[NUMBERS];
        private final double[] chance = new double[NUMBERS];
        private final int[] rangeOf = new int[NUMBERS];

        Counter(final ServerLevel level) {
            this.level = level;
            this.openBelow = new int[16][level.getSectionsCount() * 4 + 2];
        }

        SpawnStarts count(final LevelChunk chunk, final SpawnTables tables) {
            return this.count(chunk, tables, chunk.weft$watchSolid());
        }

        SpawnStarts count(final LevelChunk chunk, final SpawnTables tables, final long[] solid) {
            final int layers = solid.length * 4;
            for (int column = 0; column < 16; ++column) {
                final int[] openBelow = this.openBelow[column];
                for (int layer = 0; layer < layers; ++layer) {
                    openBelow[layer + 1] = openBelow[layer] + (isSolid(solid, layer, column) ? 0 : 4);
                }
                openBelow[layers + 1] = openBelow[layers] + 4; // above the world
            }

            final int minY = this.level.getMinY();
            final int ranges = this.readRanges(tables, minY, layers * 4 + 1);
            final Heightmap surface = chunk.weft$surface;
            final double[] bySection = new double[solid.length + 1];
            for (int z = 0; z < 16; ++z) {
                for (int x = 0; x < 16; ++x) {
                    final int heights = surface.getFirstAvailable(x, z) - minY + 1;
                    final double weight = 1.0 / (256 * heights);
                    final int[] openBelow = this.openBelow[x >> 2 | z >> 2 << 2];
                    for (int range = 0; range < ranges; ++range) {
                        final int from = this.from[range];
                        final int to = Math.min(heights, this.to[range]);
                        if (from < to) {
                            this.chance[range] += (openBelow(openBelow, to) - openBelow(openBelow, from)) * weight;
                        }
                    }
                    int below = openBelow(openBelow, 1);
                    for (int section = 0; section << 4 < heights; ++section) {
                        final int upTo = openBelow(openBelow, Math.min(section + 1 << 4, heights));
                        bySection[section] += (upTo - below) * weight;
                        below = upTo;
                    }
                }
            }
            final double[] risks = new double[NUMBERS];
            for (int i = 0; i < NUMBERS; ++i) {
                risks[i] = Hazard.of(this.chance[this.rangeOf[i]]);
            }
            return new SpawnStarts(tables.version(), risks, bySection, solid);
        }

        /** Categories with the same limits share a range. Nothing starts at the bottom of the world. */
        private int readRanges(final SpawnTables tables, final int minY, final int heights) {
            int ranges = 0;
            for (int i = 0; i < NUMBERS; ++i) {
                final SpawnTables.Table table = i == ANY_HEIGHT ? null : tables.of(CATEGORIES[i]);
                final int from = table == null ? 1 : (int)Math.clamp((long)table.minY() - minY, 1, heights);
                final int to = table == null ? heights : (int)Math.clamp((long)table.maxY() - minY + 1L, 1, heights);
                int range = 0;
                while (range < ranges && (this.from[range] != from || this.to[range] != to)) {
                    ++range;
                }
                if (range == ranges) {
                    this.from[range] = from;
                    this.to[range] = to;
                    this.chance[range] = 0.0;
                    ++ranges;
                }
                this.rangeOf[i] = range;
            }
            return ranges;
        }

        private static int openBelow(final int[] openBelow, final int height) {
            final int layer = height >> 2;
            return openBelow[layer] + (openBelow[layer + 1] == openBelow[layer] ? 0 : height & 3);
        }

        private static boolean isSolid(final long[] solid, final int layer, final int column) {
            return (solid[layer >> 2] >>> (layer & 3) * 16 + column & 1L) != 0L;
        }
    }
}
