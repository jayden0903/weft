package weft.worldgen.compile;

import java.util.Arrays;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import weft.worldgen.Beards;

/**
 * The noise step of one chunk, as {@code NoiseBasedChunkGenerator.doFill} does it: the same blocks in the same order. The calculations of the
 * world's functions are in generated subclasses, everything around them is here: which corners are needed, which cells are the same all over,
 * aquifers, ore veins. An object is the memory of one thread while it works on a chunk.
 *
 * <p>Corners: column * heights + height, columns x * n + z. Blocks: height << 8 | z << 4 | x. Blocks of a cell: y down, x, z.</p>
 */
abstract class Filler {
    static final int NONE = Integer.MAX_VALUE;
    private static final int STONE = Shared.STONE;
    private static final int AIR = Shared.AIR;
    private static final int WATER = Shared.WATER;
    private static final int LAVA = Shared.LAVA;
    private static final int NOWHERE = -32512; // DimensionType.WAY_BELOW_MIN_Y
    private static final double FLOW = 1.0 - Math.abs(144 - 100) / 25.0;

    final Shared shared;
    final Grid grid;
    private final int ny;
    private final int n1; // corner columns along z
    private final int cells;
    private final int width;
    private final int height;
    private final int parts;
    private final int layer;

    // for the generated code
    final double[][] corners;
    final double[][] arrays;
    final int[][] runs;
    final long[] tests;
    final double[] second = new double[64];
    final int[] list = new int[66];
    final BlendedData.Work blend = new BlendedData.Work();
    private final double[] same = new double[64];
    private final double[][] blocks;
    @Nullable
    private IslandData.Work islands;

    int cx;
    int cz;
    private final double[][] columnRows;
    private final long[][] limits; // bits per limit, corner column and piece
    private final long[] even; // per column of cells and piece, one bit per row of cells
    private final long[] free;
    private final long[] cellMask;
    private final int[] evenLevel;
    private final byte[] evenType;
    private final double[] density;
    private final double[] beards;
    private final double[] toggles;
    private final int[] at; // where the blocks of a cell are

    // the result
    final byte[] out;
    /** Blocks with a mark for fluids in the order of the original. */
    int[] marks = new int[1024];
    int markCount;
    /** Lava in the order of the original: the list of blocks with random ticks is in this order. */
    int[] lava = new int[1024];
    int lavaCount;
    /** Per section: the states in it but air in the order in which the original meets them, 4 bits each, how many, a bit for each, and the blocks of air. */
    final long[] order;
    final int[] orderCount;
    private final int[] seen;
    final int[] air;
    /** Per column of cells: the first cell from above that has something else than air, or -1. */
    private final int[] top;
    final int[] floorHeights = new int[256];
    final int[] surfaceHeights = new int[256];

    Filler(final Shared shared) {
        this.shared = shared;
        this.grid = shared.grid;
        final Grid grid = shared.grid;
        this.ny = grid.cornersY();
        this.cells = grid.cells();
        this.n1 = this.cells + 1;
        this.width = grid.cellWidth();
        this.height = grid.cellHeight();
        this.parts = grid.parts();
        this.layer = this.width * this.width;
        int corners = 0;
        for (final Plan.Stage stage : shared.plan.stages) {
            corners += stage.corners().size();
        }
        this.corners = new double[corners][grid.columns() * this.ny];
        this.blocks = new double[corners][grid.blocks()];
        this.arrays = new double[shared.arrays][64];
        this.runs = new int[shared.masks][66];
        this.tests = new long[shared.tests];
        this.columnRows = new double[grid.columns()][];
        this.given = new byte[grid.columns()];
        this.limits = new long[shared.limits.length][grid.columns() * this.parts];
        final int cellColumns = this.cells * this.cells;
        this.even = new long[cellColumns * this.parts];
        this.free = new long[cellColumns * this.parts];
        this.cellMask = new long[cellColumns * this.parts];
        this.evenLevel = new int[cellColumns * grid.cellsY()];
        this.evenType = new byte[cellColumns * grid.cellsY()];
        this.density = new double[grid.blocks()];
        this.beards = new double[grid.blocks()];
        this.toggles = new double[grid.blocks()];
        this.at = new int[grid.blocks()];
        for (int q = 0; q < this.at.length; ++q) {
            final int p = q % this.layer;
            this.at[q] = this.height - 1 - q / this.layer << 8 | p % this.width << 4 | p / this.width;
        }
        this.out = new byte[grid.height() << 8];
        final int sections = grid.height() >> 4;
        this.order = new long[sections];
        this.orderCount = new int[sections];
        this.seen = new int[sections];
        this.air = new int[sections];
        this.top = new int[cellColumns];
        this.minRow = Math.floorDiv(grid.minY(), 12) - 1;
        this.rowCount = shared.aquifers ? Math.floorDiv(grid.minY() + grid.height(), 12) + 1 - this.minRow + 1 : 0;
        this.centers = new int[this.rowCount * 27];
        this.level = new int[this.rowCount * 9];
        this.type = new byte[this.rowCount * 9];
        this.uniform = new byte[this.rowCount * 9];
        this.highest = new int[this.rowCount * 9];
        this.localGround = shared.pureGround ? null : new long[1024];
    }

    // ---- generated

    abstract void column(int stage, int part, int c, int x, int z, double[] row);

    abstract void density(int variant, int c, int x0, int y0, int z0, double[] out);

    /** What the density of a cell cannot be below (0) and above (1). */
    abstract void bounds(int c, double[] out);

    abstract double barrier(int c, double dy, double dx, double dz, int x, int y, int z);

    /** The first noise of the ore veins at all blocks of a cell. */
    abstract void veinToggles(int c, int x0, int y0, int z0, double[] out);

    abstract double veinRidged(int c, double dy, double dx, double dz, int x, int y, int z);

    abstract double veinGap(int c, double dy, double dx, double dz, int x, int y, int z);

    abstract double flood(int x, int y, int z);

    abstract double spread(int x, int y, int z);

    abstract double lava(int x, int y, int z);

    abstract double erosion(int x, int y, int z);

    abstract double depth(int x, int y, int z);

    abstract double barrierAt(int x, int y, int z);

    abstract int ground(int x, int z, double[] row);

    abstract void rows(int x, int z, double[] out);

    // ---- what generated code calls

    final IslandData.Work islands() {
        IslandData.Work work = this.islands;
        if (work == null) {
            this.islands = work = new IslandData.Work();
        }
        return work;
    }

    // what the flat caches cover: the chunk, or a single cell if somebody asks for a height
    private int coveredX;
    private int coveredZ;
    private int covered;

    private void covers(final int x, final int z, final int blocks) {
        this.coveredX = x >> 2;
        this.coveredZ = z >> 2;
        this.covered = blocks >> 2;
    }

    /** Whether the flat caches cover the column. Beyond them a function is asked at the very block, not at the first one of its 4x4. */
    final boolean inside(final int x, final int z) {
        final int i = (x >> 2) - this.coveredX;
        final int j = (z >> 2) - this.coveredZ;
        return i >= 0 && j >= 0 && i <= this.covered && j <= this.covered;
    }

    final double[] row(final int x, final int z) {
        return this.shared.row(x >> 2, z >> 2, this);
    }

    final void mask(final int number, final long mask) {
        Kernels.runs(mask & this.all, this.runs[number]);
    }

    private long all; // heights that this call of column() has to do

    final double[] same(final double value) {
        Arrays.fill(this.same, value);
        return this.same;
    }

    final void copy(final int from, final int to, final int c, final int part) {
        final int at = c * this.ny + part * 64;
        System.arraycopy(this.corners[from], at, this.corners[to], at, Math.min(64, this.ny - part * 64));
    }

    private static double lerp(final double t, final double a, final double b) {
        return a + t * (b - a);
    }

    /** An interpolated value at one block. */
    final double between(final int number, final int c, final double dy, final double dx, final double dz) {
        final double[] a = this.corners[number];
        final int x = c + this.n1 * this.ny;
        final int z = c + this.ny;
        final int xz = x + this.ny;
        final double p = lerp(dy, a[c], a[c + 1]);
        final double q = lerp(dy, a[x], a[x + 1]);
        final double r = lerp(dy, a[z], a[z + 1]);
        final double s = lerp(dy, a[xz], a[xz + 1]);
        return lerp(dz, lerp(dx, p, q), lerp(dx, r, s));
    }

    double leastHere;
    double mostHere;

    /** Between which values an interpolated one is in a whole cell, with more room than rounding needs. */
    final void extremes(final int number, final int c) {
        final double[] a = this.corners[number];
        final int x = c + this.n1 * this.ny;
        final int z = c + this.ny;
        final int xz = x + this.ny;
        final double low = Math.min(Math.min(Math.min(a[c], a[c + 1]), Math.min(a[x], a[x + 1])), Math.min(Math.min(a[z], a[z + 1]), Math.min(a[xz], a[xz + 1])));
        final double high = Math.max(Math.max(Math.max(a[c], a[c + 1]), Math.max(a[x], a[x + 1])), Math.max(Math.max(a[z], a[z + 1]), Math.max(a[xz], a[xz + 1])));
        final double room = 1.0E-9 * (Math.abs(low) + Math.abs(high));
        this.leastHere = low - room;
        this.mostHere = high + room;
    }

    /** An interpolated value at all blocks of a cell: along x, then y, then z. */
    final double[] between(final int number, final int c) {
        final double[] a = this.corners[number];
        final double[] out = this.blocks[number];
        final int x = c + this.n1 * this.ny;
        final int z = c + this.ny;
        final int xz = x + this.ny;
        if (this.width == 4) {
            cell4(a[c], a[c + 1], a[z], a[z + 1], a[x], a[x + 1], a[xz], a[xz + 1], this.height, out);
        } else {
            cell(a[c], a[c + 1], a[z], a[z + 1], a[x], a[x + 1], a[xz], a[xz + 1], this.width, this.height, out);
        }
        return out;
    }

    /** The same for a value that is asked for block by block: along y, then x, then z, which rounds differently. */
    final double[] across(final int number, final int c) {
        final double[] a = this.corners[number];
        final double[] out = this.blocks[number];
        final int x = c + this.n1 * this.ny;
        final int z = c + this.ny;
        final int xz = x + this.ny;
        across(a[c], a[c + 1], a[z], a[z + 1], a[x], a[x + 1], a[xz], a[xz + 1], this.width, this.height, out);
        return out;
    }

    private static void across(final double n000, final double n010, final double n001, final double n011, final double n100, final double n110, final double n101,
                               final double n111, final int width, final int height, final double[] out) {
        for (int k = 0; k < height; ++k) {
            final double dy = (double) (height - 1 - k) / height;
            final double p = n000 + dy * (n010 - n000);
            final double q = n100 + dy * (n110 - n100) - p;
            final double r = n001 + dy * (n011 - n001);
            final double s = n101 + dy * (n111 - n101) - r;
            for (int ix = 0; ix < width; ++ix) {
                final double dx = (double) ix / width;
                final double from = p + dx * q;
                final double step = r + dx * s - from;
                final int o = (k * width + ix) * width;
                for (int iz = 0; iz < width; ++iz) {
                    out[o + iz] = from + (double) iz / width * step;
                }
            }
        }
    }

    private static void cell4(final double n000, final double n010, final double n001, final double n011, final double n100, final double n110, final double n101,
                              final double n111, final int height, final double[] out) {
        final double e0 = n100 - n000;
        final double e1 = n110 - n010;
        final double e2 = n101 - n001;
        final double e3 = n111 - n011;
        for (int ix = 0; ix < 4; ++ix) {
            final double dx = ix * 0.25;
            final double a0 = n000 + dx * e0;
            final double a1 = n010 + dx * e1 - a0;
            final double b0 = n001 + dx * e2;
            final double b1 = n011 + dx * e3 - b0;
            for (int k = 0; k < height; ++k) {
                final double dy = (double) (height - 1 - k) / height;
                final double p = a0 + dy * a1;
                final double q = b0 + dy * b1 - p;
                final int o = k << 4 | ix << 2;
                out[o] = p + 0.0 * q;
                out[o + 1] = p + 0.25 * q;
                out[o + 2] = p + 0.5 * q;
                out[o + 3] = p + 0.75 * q;
            }
        }
    }

    private static void cell(final double n000, final double n010, final double n001, final double n011, final double n100, final double n110, final double n101,
                             final double n111, final int width, final int height, final double[] out) {
        final double e0 = n100 - n000;
        final double e1 = n110 - n010;
        final double e2 = n101 - n001;
        final double e3 = n111 - n011;
        for (int ix = 0; ix < width; ++ix) {
            final double dx = (double) ix / width;
            final double a0 = n000 + dx * e0;
            final double a1 = n010 + dx * e1 - a0;
            final double b0 = n001 + dx * e2;
            final double b1 = n011 + dx * e3 - b0;
            for (int k = 0; k < height; ++k) {
                final double dy = (double) (height - 1 - k) / height;
                final double p = a0 + dy * a1;
                final double q = b0 + dy * b1 - p;
                final int o = (k * width + ix) * width;
                for (int iz = 0; iz < width; ++iz) {
                    out[o + iz] = p + (double) iz / width * q;
                }
            }
        }
    }

    // ---- a chunk

    // the cells to make: all, or one column of them
    private int fromX;
    private int toX;
    private int fromZ;
    private int toZ;

    private void window(final int fromX, final int toX, final int fromZ, final int toZ) {
        this.fromX = fromX;
        this.toX = toX;
        this.fromZ = fromZ;
        this.toZ = toZ;
    }

    final void chunk(final int cx, final int cz, final Beardifier beard) {
        this.window(0, this.cells, 0, this.cells);
        this.covers(cx * 16, cz * 16, 16);
        Arrays.fill(this.seen, 0);
        Arrays.fill(this.orderCount, 0);
        Arrays.fill(this.order, 0L);
        Arrays.fill(this.air, 0);
        Arrays.fill(this.top, -1);
        this.markCount = 0;
        this.lavaCount = 0;
        final int[] items = beard.weft$items();
        this.corners(cx, cz, items);
        this.clear();
        for (int i = 0; i < this.cells; ++i) {
            for (int j = 0; j < this.cells; ++j) {
                this.cellColumn(i, j, items, beard);
            }
        }
    }

    /** Everything at the corners of the cells. */
    private void corners(final int cx, final int cz, @Nullable final int[] items) {
        this.cx = cx;
        this.cz = cz;
        this.carving = false;
        if (this.localGround != null) {
            Arrays.fill(this.localGround, 0L);
        }
        final Plan plan = this.shared.plan;
        for (int i = this.fromX; i <= this.toX; ++i) {
            for (int j = this.fromZ; j <= this.toZ; ++j) {
                this.columnRows[i * this.n1 + j] = this.row(cx * 16 + i * this.width, cz * 16 + j * this.width);
            }
        }
        this.columns = this.shared.columns();
        this.freeCells(items);
        Arrays.fill(this.even, 0L);
        if (this.shared.aquifers) {
            this.prepare();
        }
        for (int stage = 0; stage < plan.stages.size(); ++stage) {
            this.stage(stage, plan.stages.get(stage));
            if (stage == 0) {
                this.evenCells();
                if (this.shared.guesses) {
                    this.exact(plan.stages.getFirst());
                }
                this.share(plan.stages.getFirst().corners());
            }
        }
        if (plan.stages.isEmpty()) {
            this.evenCells();
        }
        this.columns = null; // it can go when memory gets low
    }

    /**
     * The height above the highest block of a column whose state is in the mask, or the lowest height, without structures. The mask has every state but air
     * and the fluids, and air never.
     */
    final int height(final int x, final int z, final int mask) {
        final int i = (x & 15) / this.width;
        final int j = (z & 15) / this.width;
        this.window(i, i + 1, j, j + 1);
        this.covers(x & -this.width, z & -this.width, this.width);
        this.corners(x >> 4, z >> 4, null);
        final Plan plan = this.shared.plan;
        final int cell = i * this.cells + j;
        final int x0 = x & -this.width;
        final int z0 = z & -this.width;
        for (int k = this.grid.cellsY() - 1; k >= 0; --k) {
            final int part = k >> 6;
            final long bit = 1L << k;
            final int y0 = this.grid.cornerHeight(k);
            if ((this.even[cell * this.parts + part] & bit) != 0L || (this.says(plan.open, cell, part) & bit) != 0L && this.even(i, j, k)) {
                final int number = cell * this.grid.cellsY() + k;
                final int level = this.evenLevel[number];
                if (level > y0 && (mask & 1 << this.evenType[number]) != 0) {
                    return level - y0 >= this.height || level == NONE ? y0 + this.height : level;
                }
                continue;
            }
            if ((this.says(plan.solid, cell, part) & bit) != 0L) {
                return y0 + this.height;
            }
            this.density(0, (i * this.n1 + j) * this.ny + k, x0, y0, z0, this.density);
            for (int y = this.height - 1; y >= 0; --y) {
                final double density = this.density[((this.height - 1 - y) * this.width + (x - x0)) * this.width + (z - z0)];
                if (density > 0.0 || (mask & 1 << this.substance(x, y0 + y, z, density)) != 0) {
                    return y0 + y + 1;
                }
            }
        }
        return this.grid.minY();
    }

    /** Whether a column of cells is one of those to make. */
    private boolean wanted(final int cell) {
        final int i = cell / this.cells;
        final int j = cell % this.cells;
        return i >= this.fromX && i < this.toX && j >= this.fromZ && j < this.toZ;
    }

    private void freeCells(@Nullable final int[] items) {
        Arrays.fill(this.free, -1L);
        if (items == null) {
            return;
        }
        for (int at = 0; at < items.length; at += Beards.SIZE) {
            final int b = at + Beards.BOUNDS;
            // the rows of cells whose blocks it can reach
            final int from = Math.max(0, Math.floorDiv(items[b + 1] - this.grid.minY(), this.height));
            final int to = Math.min(this.grid.cellsY() - 1, Math.floorDiv(items[b + 4] - this.grid.minY(), this.height));
            for (int i = 0; i < this.cells; ++i) {
                final int x0 = this.cx * 16 + i * this.width;
                if (x0 + this.width <= items[b] || x0 > items[b + 3]) {
                    continue;
                }
                for (int j = 0; j < this.cells; ++j) {
                    final int z0 = this.cz * 16 + j * this.width;
                    if (z0 + this.width <= items[b + 2] || z0 > items[b + 5]) {
                        continue;
                    }
                    for (int k = from; k <= to; ++k) {
                        this.free[(i * this.cells + j) * this.parts + (k >> 6)] &= ~(1L << k);
                    }
                }
            }
        }
    }

    private void stage(final int number, final Plan.Stage stage) {
        final boolean everywhere = stage.needed() == Proof.YES;
        if (!everywhere) {
            for (int i = 0; i < this.cells * this.cells; ++i) {
                for (int part = 0; part < this.parts; ++part) {
                    this.cellMask[i * this.parts + part] = this.wanted(i) ? this.says(stage.needed(), i, part) & this.cellRows(part) : 0L;
                }
            }
        }
        for (int i = this.fromX; i <= this.toX; ++i) {
            for (int j = this.fromZ; j <= this.toZ; ++j) {
                final int c = i * this.n1 + j;
                if (number == 0 && this.known(stage.corners(), i, j, c)) {
                    continue;
                }
                for (int part = 0; part < this.parts; ++part) {
                    this.column(number, part, i, j, everywhere ? this.cornerRows(part) : this.cornerRows(part) & this.near(i, j, part));
                }
            }
        }
        for (int l = 0; l < this.shared.limits.length; ++l) {
            if (stage.corners().contains(this.shared.limits[l].corner())) {
                for (int i = this.fromX; i <= this.toX; ++i) {
                    for (int j = this.fromZ; j <= this.toZ; ++j) {
                        this.bits(l, i * this.n1 + j);
                    }
                }
            }
        }
    }

    /** The corners in one column of all cells with a bit in cellMask. */
    private long near(final int i, final int j, final int part) {
        long near = 0L;
        for (int k = Math.max(this.fromX, i - 1); k <= Math.min(this.toX - 1, i); ++k) {
            for (int l = Math.max(this.fromZ, j - 1); l <= Math.min(this.toZ - 1, j); ++l) {
                final int cell = (k * this.cells + l) * this.parts + part;
                near |= this.cellMask[cell] | this.cellMask[cell] << 1 | (part > 0 ? this.cellMask[cell - 1] >>> 63 : 0L);
            }
        }
        return near;
    }

    private void column(final int stage, final int part, final int i, final int j, final long mask) {
        if (mask != 0L) {
            final int c = i * this.n1 + j;
            this.all = mask;
            Kernels.runs(mask, this.runs[0]);
            this.column(stage, part, c, this.cx * 16 + i * this.width, this.cz * 16 + j * this.width, this.columnRows[c]);
        }
    }

    private void bits(final int number, final int c) {
        final Proof.Limit limit = this.shared.limits[number];
        final double[] values = this.corners[limit.corner()];
        for (int part = 0; part < this.parts; ++part) {
            this.limits[number][c * this.parts + part] = limit.bits(values, c * this.ny + part * 64, Math.min(64, this.ny - part * 64));
        }
    }

    // ---- the first stage

    /** Per column: 0 calculated here, 1 from a neighbour, 2 from a neighbour with values added. */
    private final byte[] given;

    /** Calculates the values that were only known to be below 0, for the cells whose blocks have to be looked at. */
    private void exact(final Plan.Stage stage) {
        for (int i = 0; i < this.cells * this.cells; ++i) {
            for (int part = 0; part < this.parts; ++part) {
                this.cellMask[i * this.parts + part] = this.wanted(i) ? ~this.even[i * this.parts + part] & this.cellRows(part) : 0L;
            }
        }
        for (int i = this.fromX; i <= this.toX; ++i) {
            for (int j = this.fromZ; j <= this.toZ; ++j) {
                final int c = i * this.n1 + j;
                boolean some = false;
                for (int part = 0; part < this.parts; ++part) {
                    final long near = this.near(i, j, part) & this.cornerRows(part);
                    long unknown = 0L;
                    if (near != 0L) {
                        for (final int number : this.shared.plan.guessed) {
                            final double[] values = this.corners[number];
                            for (int k = 0, at = c * this.ny + part * 64; k < Math.min(64, this.ny - part * 64); ++k) {
                                unknown |= values[at + k] == Shortcuts.UNKNOWN ? 1L << k : 0L;
                            }
                        }
                    }
                    if ((unknown & near) != 0L) {
                        this.column(this.shared.plan.stages.size(), part, i, j, unknown & near);
                        some = true;
                    }
                }
                if (some) {
                    this.given[c] = this.given[c] == 0 ? 0 : (byte) 2;
                    for (int l = 0; l < this.shared.limits.length; ++l) {
                        if (stage.corners().contains(this.shared.limits[l].corner())) {
                            this.bits(l, c);
                        }
                    }
                }
            }
        }
    }

    /** Takes a column on the border of the chunk from the neighbour that has it too. */
    private boolean known(final List<Integer> numbers, final int i, final int j, final int c) {
        this.given[c] = 0;
        if (i % this.cells != 0 && j % this.cells != 0) {
            return false;
        }
        final double[] values = this.columns.get(this.cx * this.cells + i, this.cz * this.cells + j);
        if (values == null) {
            return false;
        }
        int from = 0;
        for (int n = 0; n < numbers.size(); ++n, from += this.ny) {
            System.arraycopy(values, from, this.corners[numbers.get(n)], c * this.ny, this.ny);
        }
        this.given[c] = 1;
        return true;
    }

    private Shared.Columns columns;

    private void share(final List<Integer> numbers) {
        for (int i = this.fromX; i <= this.toX; ++i) {
            for (int j = this.fromZ; j <= this.toZ; ++j) {
                final int c = i * this.n1 + j;
                if (i % this.cells != 0 && j % this.cells != 0 || this.given[c] == 1) {
                    continue;
                }
                final double[] values = new double[numbers.size() * this.ny];
                for (int n = 0; n < numbers.size(); ++n) {
                    System.arraycopy(this.corners[numbers.get(n)], c * this.ny, values, n * this.ny, this.ny);
                }
                this.columns.put(this.cx * this.cells + i, this.cz * this.cells + j, values);
            }
        }
    }

    private long cornerRows(final int part) {
        final int count = this.ny - part * 64;
        return count >= 64 ? -1L : (1L << count) - 1L;
    }

    private long cellRows(final int part) {
        final int count = this.grid.cellsY() - part * 64;
        return count >= 64 ? -1L : count <= 0 ? 0L : (1L << count) - 1L;
    }

    /** For which rows of a column of cells a statement is true. */
    private long says(final Proof.Says says, final int cell, final int part) {
        return switch (says) {
            case Proof.Fixed fixed -> fixed.value() ? -1L : 0L;
            case Proof.Corners corners -> this.corners(corners, cell, part);
            case Proof.Given given -> (given.number() == 0 ? this.even : this.free)[cell * this.parts + part];
            case Proof.Not not -> ~this.says(not.a(), cell, part);
            case Proof.Both both -> {
                final long first = this.says(both.a(), cell, part);
                yield first == 0L ? 0L : first & this.says(both.b(), cell, part);
            }
            case Proof.Either either -> {
                final long first = this.says(either.a(), cell, part);
                yield first == -1L ? -1L : first | this.says(either.b(), cell, part);
            }
            case Proof.Rows rows -> {
                long bits = 0L;
                for (int i = part * 64; i < Math.min(rows.rows().length, part * 64 + 64); ++i) {
                    bits |= rows.rows()[i] ? 1L << i : 0L;
                }
                yield bits;
            }
        };
    }

    private long corners(final Proof.Corners says, final int cell, final int part) {
        final long[] bits = this.limits[says.limit()];
        final int c = (cell / this.cells * this.n1 + cell % this.cells) * this.parts;
        final int z = c + this.parts;
        final int x = c + this.n1 * this.parts;
        final int xz = x + this.parts;
        final boolean last = part == this.parts - 1;
        if (says.all()) {
            final long here = bits[c + part] & bits[z + part] & bits[x + part] & bits[xz + part];
            final long next = last ? 0L : bits[c + part + 1] & bits[z + part + 1] & bits[x + part + 1] & bits[xz + part + 1];
            return here & (here >>> 1 | next << 63);
        }
        final long here = bits[c + part] | bits[z + part] | bits[x + part] | bits[xz + part];
        final long next = last ? 0L : bits[c + part + 1] | bits[z + part + 1] | bits[x + part + 1] | bits[xz + part + 1];
        return ~(here | here >>> 1 | next << 63);
    }

    // ---- cells without any density

    private void evenCells() {
        for (int i = this.fromX; i < this.toX; ++i) {
            for (int j = this.fromZ; j < this.toZ; ++j) {
                final int cell = i * this.cells + j;
                for (int part = 0; part < this.parts; ++part) {
                    long open = this.says(this.shared.openFirst, cell, part) & this.free[cell * this.parts + part] & this.cellRows(part);
                    long even = 0L;
                    while (open != 0L) {
                        final int row = Long.numberOfTrailingZeros(open);
                        open &= open - 1L;
                        even |= this.even(i, j, part * 64 + row) ? 1L << row : 0L;
                    }
                    this.even[cell * this.parts + part] = even;
                }
            }
        }
    }

    /** From this row of cells on there is only air. */
    private int clear;

    private void clear() {
        int k = this.grid.cellsY() - 1;
        search:
        for (; k >= 0; --k) {
            final int y0 = this.grid.cornerHeight(k);
            for (int cell = 0; cell < this.cells * this.cells; ++cell) {
                final int number = cell * this.grid.cellsY() + k;
                if ((this.even[cell * this.parts + (k >> 6)] >>> k & 1L) == 0L || this.evenType[number] != AIR && this.evenLevel[number] > y0) {
                    break search;
                }
            }
            this.air[k * this.height >> 4] += this.height << 8;
        }
        this.clear = k + 1;
        final int from = this.clear * this.height << 8;
        Arrays.fill(this.out, 0, from, (byte) STONE);
        Arrays.fill(this.out, from, this.out.length, (byte) AIR);
    }

    /** Whether the fluid has one level in the whole cell and no block needs an update: then the level and the fluid are written down. */
    private boolean even(final int i, final int j, final int k) {
        final int y0 = this.grid.cornerHeight(k);
        final int number = (i * this.cells + j) * this.grid.cellsY() + k;
        if (y0 + this.height <= this.shared.bottom || this.shared.aquifers && y0 + this.height <= this.shared.lavaTop) {
            this.evenLevel[number] = NONE;
            this.evenType[number] = LAVA;
            return true;
        }
        final int aquifers = this.aquifers(this.cx * 16 + i * this.width, y0, this.cz * 16 + j * this.width);
        this.evenLevel[number] = this.levelHere;
        this.evenType[number] = (byte) (aquifers == DRY ? AIR : this.typeHere);
        return aquifers != UNEVEN;
    }

    private static final int UNEVEN = 0;
    private static final int DRY = 1;
    private static final int EVEN = 2;
    private int levelHere;
    private int typeHere;

    /**
     * The fluids of a whole cell. DRY: every block without density is air. EVEN: all aquifers that could be near have the same level and fluid, written
     * to levelHere and typeHere.
     *
     * <p>Six blocks above the highest level every pair of aquifers has a pressure below 0, so there is no wall between them: with both levels under the
     * block, {@link #pressure} has (distance to the middle of the levels - half of their difference) / -2.5, so at most -2.2, where the noise of the
     * barrier is not asked any more.</p>
     */
    private int aquifers(final int x0, final int y0, final int z0) {
        final Shared shared = this.shared;
        this.levelHere = shared.seaLevel;
        this.typeHere = shared.fluid;
        if (!shared.aquifers) {
            return y0 < shared.bottom ? UNEVEN : y0 >= shared.seaLevel ? DRY : EVEN;
        }
        if (y0 <= shared.lavaTop) {
            return UNEVEN;
        }
        if (y0 >= this.dryFrom) {
            return DRY;
        }
        if (Math.floorDiv(y0 + 1, 12) - 1 >= this.skyRow) {
            return y0 >= shared.seaLevel ? DRY : EVEN;
        }
        final int lastY = Math.floorDiv(y0 + this.height, 12);
        int found = -1;
        int top = NOWHERE;
        boolean even = true;
        for (int gy = Math.floorDiv(y0 + 1, 12); gy <= lastY; ++gy) {
            for (int gz = z0 - 5 >> 4; gz <= z0 + this.width - 6 >> 4; ++gz) {
                for (int gx = x0 - 5 >> 4; gx <= x0 + this.width - 6 >> 4; ++gx) {
                    final int first = this.cell(gx, gy - 1, gz);
                    even &= this.uniform(first) && (found < 0 || this.equal(found, first));
                    found = first;
                    top = Math.max(top, this.highest[first]);
                }
            }
        }
        if (y0 >= top + 6 || even && y0 >= top) {
            return DRY;
        }
        if (!even) {
            return UNEVEN;
        }
        this.levelHere = this.level[found];
        this.typeHere = this.type[found];
        return EVEN;
    }

    // ---- cells

    private void cellColumn(final int i, final int j, @Nullable final int[] items, final Beardifier beard) {
        final Plan plan = this.shared.plan;
        final int cell = i * this.cells + j;
        final int x0 = this.cx * 16 + i * this.width;
        final int z0 = this.cz * 16 + j * this.width;
        // structures near this column of cells, -1: not known for cells of this size
        final int count = items == null ? 0 : this.width == 4 && this.height == 8 ? Beards.column(items, x0, z0, this.near) : -1;
        for (int part = this.parts - 1; part >= 0; --part) {
            final long free = this.free[cell * this.parts + part];
            final long even = this.even[cell * this.parts + part];
            final long solid = this.says(plan.solid, cell, part);
            final long open = this.says(plan.open, cell, part);
            final long veins = this.says(plan.veins, cell, part);
            long inside0 = 0L;
            long outside0 = 0L;
            long inside1 = 0L;
            long outside1 = 0L;
            if (!plan.choices.isEmpty()) {
                inside0 = this.says(plan.choices.getFirst().inside(), cell, part);
                outside0 = this.says(plan.choices.getFirst().outside(), cell, part);
                if (plan.choices.size() > 1) {
                    inside1 = this.says(plan.choices.get(1).inside(), cell, part);
                    outside1 = this.says(plan.choices.get(1).outside(), cell, part);
                }
            }
            for (int row = Math.min(64, this.clear - part * 64) - 1; row >= 0; --row) {
                final int k = part * 64 + row;
                final long bit = 1L << row;
                if ((even & bit) != 0L) {
                    this.evenCell(i, j, k);
                    continue;
                }
                final int c = (i * this.n1 + j) * this.ny + k;
                final int y0 = this.grid.cornerHeight(k);
                boolean full = (solid & bit) != 0L;
                boolean empty = (open & bit) != 0L;
                final boolean beards = (free & bit) == 0L && count != 0 && (count < 0 || Beards.bound(items, this.near, count, x0, y0, z0));
                if (beards) {
                    full = false;
                    empty = false;
                    if (count > 0) {
                        // solid or open if the sum with the structures is so at every block
                        this.bounds(c, this.bounds);
                        full = this.bounds[0] + this.near.low > 1.0E-6;
                        empty = this.bounds[1] + this.near.high < -1.0E-6;
                    }
                }
                if (empty && this.even(i, j, k)) {
                    this.evenCell(i, j, k);
                    continue;
                }
                final boolean vein = (veins & bit) != 0L;
                if (full) {
                    if (vein) {
                        this.ores(i, j, k, c);
                    } else {
                        final int section = k * this.height >> 4;
                        if (this.top[cell] < 0) {
                            this.top[cell] = k;
                        }
                        if ((this.seen[section] & 1) == 0) {
                            this.meet(section, STONE);
                        }
                    }
                    continue;
                }
                final int variant = ((inside0 & bit) != 0L ? 1 : (outside0 & bit) != 0L ? 2 : 0) + ((inside1 & bit) != 0L ? 3 : (outside1 & bit) != 0L ? 6 : 0);
                this.density(variant, c, x0, y0, z0, this.density);
                if (beards) {
                    this.beards(items, beard, count, x0, y0, z0);
                }
                this.blocks(i, j, k, c, vein);
            }
        }
    }

    private final Beards.List near = new Beards.List();

    private final double[] bounds = new double[2];

    private void beards(final int[] items, final Beardifier beard, final int count, final int x0, final int y0, final int z0) {
        if (count > 0) {
            Beards.add(items, this.near, count, x0, y0, z0, this.beards, this.density);
            return;
        }
        for (int q = 0; q < this.density.length; ++q) {
            final int p = q % this.layer;
            this.density[q] += beard.compute(new DensityFunction.SinglePointContext(x0 + p / this.width, y0 + this.height - 1 - q / this.layer, z0 + p % this.width));
        }
    }

    /** A cell without stone and with one level of its fluid. */
    private void evenCell(final int i, final int j, final int k) {
        final int cell = i * this.cells + j;
        final int number = cell * this.grid.cellsY() + k;
        final int y0 = this.grid.cornerHeight(k);
        final int section = k * this.height >> 4;
        final int base = k * this.height << 8 | j * this.width << 4 | i * this.width;
        final int type = this.evenType[number];
        final int level = this.evenLevel[number];
        final int wet = type == AIR || level <= y0 ? 0 : level - y0 >= this.height || level == NONE ? this.height : level - y0;
        for (int y = wet; y < this.height; ++y) {
            this.fill(base + (y << 8), (byte) AIR);
        }
        this.air[section] += (this.height - wet) * this.layer;
        if (wet == 0) {
            return;
        }
        for (int y = 0; y < wet; ++y) {
            this.fill(base + (y << 8), (byte) type);
        }
        if (this.top[cell] < 0) {
            this.top[cell] = k;
        }
        if ((this.seen[section] & 1 << type) == 0) {
            this.meet(section, type);
        }
        if (type == LAVA) {
            this.lavaRoom();
            for (int y = wet - 1; y >= 0; --y) {
                for (int x = 0; x < this.width; ++x) {
                    for (int z = 0; z < this.width; ++z) {
                        this.lava[this.lavaCount++] = base + (y << 8 | z << 4 | x);
                    }
                }
            }
        }
    }

    private void lavaRoom() {
        if (this.lavaCount + this.grid.blocks() > this.lava.length) {
            this.lava = Arrays.copyOf(this.lava, this.lava.length * 2 + this.grid.blocks());
        }
    }

    private void fill(final int at, final byte state) {
        final byte[] out = this.out;
        if (this.width == 4) {
            for (int o = at; o < at + 64; o += 16) {
                out[o] = state;
                out[o + 1] = state;
                out[o + 2] = state;
                out[o + 3] = state;
            }
        } else {
            for (int z = 0; z < this.width; ++z) {
                Arrays.fill(out, at + z * 16, at + z * 16 + this.width, state);
            }
        }
    }

    /** A state that the section had not had. */
    private void meet(final int section, final int state) {
        this.seen[section] |= 1 << state;
        this.order[section] |= (long) state << 4 * this.orderCount[section]++;
    }

    private static final double RICH = 0.4F * (1.0 - 1.0E-9); // less than this is no ore

    /** The blocks of a cell from their density. */
    private void blocks(final int i, final int j, final int k, final int c, final boolean vein) {
        final int size = this.grid.blocks();
        final double[] d = this.density;
        final byte[] out = this.out;
        final int[] at = this.at;
        final int x0 = this.cx * 16 + i * this.width;
        final int y0 = this.grid.cornerHeight(k);
        final int z0 = this.cz * 16 + j * this.width;
        final int base = k * this.height << 8 | j * this.width << 4 | i * this.width;
        final int section = k * this.height >> 4;
        final int aquifers = this.aquifers(x0, y0, z0);
        final int level = aquifers == DRY ? NOWHERE : this.levelHere;
        final int type = this.typeHere;
        int airs = 0;
        if (aquifers == DRY && !vein) {
            for (int q = 0; q < size; ++q) {
                final int open = d[q] > 0.0 ? STONE : AIR; // 0 or 1; without a branch, which nobody could foresee
                out[base + at[q]] = (byte) open;
                airs += open;
            }
            this.air[section] += airs;
            if (airs < size) {
                this.meet(i, j, k, base, 1);
            }
            return;
        }
        if (this.markCount + size > this.marks.length) {
            this.marks = Arrays.copyOf(this.marks, this.marks.length * 2 + size);
        }
        this.lavaRoom();
        if (vein) {
            this.veinToggles(c, x0, y0, z0, this.toggles);
        }
        final boolean near = aquifers == UNEVEN && this.height <= 8 && this.shared.aquifers && y0 > this.shared.lavaTop;
        if (near) {
            Arrays.fill(this.nearCount, 0);
        }
        int states = 0;
        int others = 0;
        for (int q = 0; q < size; ++q) {
            final double density = d[q];
            int state = STONE;
            this.flow = false;
            if (!(density > 0.0)) {
                final int iy = this.height - 1 - q / this.layer;
                final int p = q & this.layer - 1;
                state = aquifers != UNEVEN ? y0 + iy < level ? type : AIR
                    : near ? this.substance(x0, y0, z0, p / this.width, iy, p & this.width - 1, density)
                    : this.substance(x0 + p / this.width, y0 + iy, z0 + (p & this.width - 1), density);
            }
            if (state == STONE) {
                if (!vein || !(Math.abs(this.toggles[q]) >= RICH)) {
                    continue;
                }
                this.flow = false;
                state = this.vein(x0, y0, z0, c, q);
                if (state == STONE) {
                    continue;
                }
            }
            final int to = base + at[q];
            out[to] = (byte) state;
            states |= 1 << state;
            ++others;
            if (state == AIR) {
                ++airs;
            } else if (state == LAVA) {
                this.lava[this.lavaCount++] = to;
            }
            if (this.flow && (state == WATER || state == LAVA)) {
                this.marks[this.markCount++] = to;
            }
        }
        this.air[section] += airs;
        this.meet(i, j, k, base, others < size ? states | 1 : states);
    }

    /** A cell of stone with ore veins. */
    private void ores(final int i, final int j, final int k, final int c) {
        final int x0 = this.cx * 16 + i * this.width;
        final int y0 = this.grid.cornerHeight(k);
        final int z0 = this.cz * 16 + j * this.width;
        final int base = k * this.height << 8 | j * this.width << 4 | i * this.width;
        final double[] toggles = this.toggles;
        this.veinToggles(c, x0, y0, z0, toggles);
        int states = 0;
        int others = 0;
        for (int q = 0; q < toggles.length; ++q) {
            if (Math.abs(toggles[q]) >= RICH) {
                final int state = this.vein(x0, y0, z0, c, q);
                if (state != STONE) {
                    this.out[base + this.at[q]] = (byte) state;
                    states |= 1 << state;
                    ++others;
                }
            }
        }
        this.meet(i, j, k, base, others < toggles.length ? states | 1 : states);
    }

    /** The states of a cell that its section had not had, in the order of the original. */
    private void meet(final int i, final int j, final int k, final int base, final int all) {
        final int section = k * this.height >> 4;
        final int states = all & ~(1 << AIR);
        if (states != 0 && this.top[i * this.cells + j] < 0) {
            this.top[i * this.cells + j] = k;
        }
        int fresh = states & ~this.seen[section];
        for (int q = 0; fresh != 0; ++q) {
            final int state = this.out[base + this.at[q]];
            if ((fresh & 1 << state) != 0) {
                this.meet(section, state);
                fresh &= ~(1 << state);
            }
        }
    }

    /** The lowest free height above the ground and above everything, 0 if there is nothing. {@code below}: blocks below the first one here. */
    final void heights(final int below) {
        final byte[] out = this.out;
        for (int column = 0; column < 256; ++column) {
            final int x = column & 15;
            final int z = column >> 4;
            int at = this.top[x / this.width * this.cells + z / this.width] * this.height + this.height - 1 << 8 | column;
            while (at >= 0 && out[at] == AIR) {
                at -= 256;
            }
            this.surfaceHeights[column] = at < 0 ? 0 : (at >> 8) + 1 + below;
            while (at >= 0 && out[at] >= AIR && out[at] <= LAVA) {
                at -= 256;
            }
            this.floorHeights[column] = at < 0 ? 0 : (at >> 8) + 1 + below;
        }
    }

    // ---- random numbers (Xoroshiro128++, or another generator that is asked itself)

    private long r0;
    private long r1;
    @Nullable
    private RandomSource other;

    private void seed(final int x, final int y, final int z, final Shared.Random random) {
        if (random.other() != null) {
            this.other = random.other().at(x, y, z);
            return;
        }
        this.other = null;
        long l = (long) (x * 3129871) ^ z * 116129781L ^ y;
        l = l * l * 42317861L + l * 11L;
        this.r0 = l >> 16 ^ random.lo();
        this.r1 = random.hi();
        if ((this.r0 | this.r1) == 0L) {
            this.r0 = -7046029254386353131L;
            this.r1 = 7640891576956012809L;
        }
    }

    private long next() {
        final long l = this.r0;
        final long m = this.r1;
        final long q = m ^ l;
        this.r0 = Long.rotateLeft(l, 49) ^ q ^ q << 21;
        this.r1 = Long.rotateLeft(q, 28);
        return Long.rotateLeft(l + m, 17) + l;
    }

    private int next(final int bound) {
        if (this.other != null) {
            return this.other.nextInt(bound);
        }
        long product = (this.next() & 0xFFFFFFFFL) * bound;
        long low = product & 0xFFFFFFFFL;
        if (low < bound) {
            for (final int i = Integer.remainderUnsigned(~bound + 1, bound); low < i; low = product & 0xFFFFFFFFL) {
                product = (this.next() & 0xFFFFFFFFL) * bound;
            }
        }
        return (int) (product >> 32);
    }

    private float nextFloat() {
        return this.other != null ? this.other.nextFloat() : (this.next() >>> 40) * 5.9604645E-8F;
    }

    // ---- ore veins

    /** The ore at block q of a cell, or 0. */
    private int vein(final int x0, final int y0, final int z0, final int c, final int q) {
        final double toggle = this.toggles[q];
        final int p = q & this.layer - 1;
        final int ix = p / this.width;
        final int iy = this.height - 1 - q / this.layer;
        final int iz = p & this.width - 1;
        final int x = x0 + ix;
        final int y = y0 + iy;
        final int z = z0 + iz;
        final boolean copper = toggle > 0.0;
        final double abs = Math.abs(toggle);
        final int up = (copper ? 50 : -8) - y;
        final int down = y - (copper ? 0 : -60);
        if (down < 0 || up < 0 || abs + clampedMap(Math.min(up, down), 0.0, 20.0, -0.2, 0.0) < 0.4F) {
            return STONE;
        }
        this.seed(x, y, z, this.shared.oreRandom);
        final double dy = (double) iy / this.height;
        final double dx = (double) ix / this.width;
        final double dz = (double) iz / this.width;
        if (this.nextFloat() > 0.7F || this.veinRidged(c, dy, dx, dz, x, y, z) >= 0.0) {
            return STONE;
        }
        final int first = copper ? Shared.COPPER : Shared.IRON;
        if (this.nextFloat() < clampedMap(abs, 0.4F, 0.6F, 0.1F, 0.3F) && this.veinGap(c, dy, dx, dz, x, y, z) > -0.3F) {
            return this.nextFloat() < 0.02F ? first + 1 : first;
        }
        return first + 2;
    }

    // ---- aquifers

    /** 3 x 3 cells of 16 x 12 x 16 blocks around the chunk, from this row up. */
    private final int minRow;
    private final int rowCount;
    private final int[] centers;
    private final int[] level;
    private final byte[] type; // 0: not known yet
    private final byte[] uniform; // of the 12 cells from this one on: 1 all have the same level, 2 not, 0 not known
    private final int[] highest; // level of these 12
    /**
     * From this height up every block without density is air. A level is that of the open world, or none, or at most the lowest surface at 13 places around
     * the centre, see {@link #status}. They are 16 blocks apart, and one of them always lies in this chunk, in its first 3 x 3 columns of 4x4 blocks. So no
     * level is above the highest of these nine surfaces or the sea, and 6 blocks above all levels there is no pressure.
     */
    private int dryFrom;
    private int skyRow; // from this row up every centre is far above the ground and has the fluid of the open world
    @Nullable
    private final long[] localGround;
    boolean flow; // the block needs an update of its fluid

    /** What the aquifer of the original is left with by the last block of its loop, the lowest one of the last column. */
    boolean lastFlow() {
        final int state = this.out[255];
        if (!this.shared.aquifers || state != AIR && state != WATER && state != LAVA) {
            return false;
        }
        this.substance(this.cx * 16 + 15, this.grid.minY(), this.cz * 16 + 15, -1.0E9); // open whatever the walls add
        return this.flow;
    }
    private boolean carving; // asked for by carvers and not for a chunk that is made now
    private double barrier;

    private int cell(final int gx, final int gy, final int gz) {
        return ((gy - this.minRow) * 3 + gz - this.cz + 1) * 3 + gx - this.cx + 1;
    }

    /** NoiseChunk.preliminarySurfaceLevel */
    final int surface(final int x, final int z) {
        final int qx = x >> 2;
        final int qz = z >> 2;
        int corner;
        if (this.localGround != null) {
            final long key = ((qx & 0xFFFFFFL) << 24 | qz & 0xFFFFFFL) << 16;
            final int slot = (qx & 31) << 5 | qz & 31;
            final long known = this.localGround[slot];
            if ((known & 0xFFFFL) != 0L && (known & -65536L) == key) {
                corner = (int) (known & 0xFFFFL) - 2;
            } else {
                corner = this.ground(qx << 2, qz << 2, this.shared.row(qx, qz, this));
                this.localGround[slot] = key | corner + 2;
            }
        } else {
            corner = this.shared.ground(qx, qz);
            if (corner == -2) {
                corner = this.ground(qx << 2, qz << 2, this.shared.row(qx, qz, this));
                this.shared.ground(qx, qz, corner);
            }
        }
        return corner < 0 ? NONE : this.grid.cornerHeight(corner);
    }

    private void prepare() {
        final int count = this.rowCount * 9;
        for (int cell = 0; cell < count; ++cell) {
            final int gx = this.cx - 1 + cell % 3;
            final int gz = this.cz - 1 + cell / 3 % 3;
            final int gy = this.minRow + cell / 9;
            this.seed(gx, gy, gz, this.shared.aquiferRandom);
            this.centers[cell * 3] = gx * 16 + this.next(10);
            this.centers[cell * 3 + 1] = gy * 12 + this.next(9);
            this.centers[cell * 3 + 2] = gz * 16 + this.next(10);
            this.type[cell] = 0;
            this.uniform[cell] = 0;
        }
        this.skyRow = NONE;
        rows:
        for (int row = this.rowCount - 1; row >= 0; --row) {
            for (int cell = row * 9; cell < row * 9 + 9; ++cell) {
                final int y = this.centers[cell * 3 + 1];
                if (y < this.shared.bottom || !(y - 12 > this.surface(this.centers[cell * 3], this.centers[cell * 3 + 2]) + 8)) {
                    break rows;
                }
            }
            this.skyRow = this.minRow + row;
        }
        int top = Math.max(this.shared.seaLevel, -54);
        for (int i = 0; i < 9; ++i) {
            top = Math.max(top, this.surface(this.cx * 16 + i % 3 * 4, this.cz * 16 + i / 3 * 4));
        }
        this.dryFrom = top == NONE ? NONE : top + 6;
    }

    /** What is known about the aquifers of the chunk, for its carvers. */
    @Nullable
    final long[] save() {
        if (!this.shared.aquifers) {
            return null;
        }
        final int count = this.rowCount * 9;
        final long[] saved = new long[count + 1];
        for (int cell = 0; cell < count; ++cell) {
            final int gx = this.cx - 1 + cell % 3;
            final int gz = this.cz - 1 + cell / 3 % 3;
            final int gy = this.minRow + cell / 9;
            saved[cell] = this.centers[cell * 3] - gx * 16 | this.centers[cell * 3 + 1] - gy * 12 << 4 | this.centers[cell * 3 + 2] - gz * 16 << 8 | this.type[cell] << 12
                | (this.type[cell] == 0 ? 0L : (long) this.level[cell] << 32);
        }
        saved[count] = this.skyRow;
        return saved;
    }

    /** For the carvers of a chunk. @param saved null if the chunk was not made here */
    final void load(final int cx, final int cz, @Nullable final long[] saved) {
        this.cx = cx;
        this.cz = cz;
        this.covers(cx * 16, cz * 16, 16);
        this.carving = true;
        if (this.localGround != null) {
            Arrays.fill(this.localGround, 0L);
        }
        if (!this.shared.aquifers) {
            return;
        }
        if (saved == null) {
            this.prepare();
            return;
        }
        final int count = this.rowCount * 9;
        for (int cell = 0; cell < count; ++cell) {
            final int v = (int) saved[cell];
            this.centers[cell * 3] = (cx - 1 + cell % 3) * 16 + (v & 15);
            this.centers[cell * 3 + 1] = (this.minRow + cell / 9) * 12 + (v >> 4 & 15);
            this.centers[cell * 3 + 2] = (cz - 1 + cell / 3 % 3) * 16 + (v >> 8 & 15);
            this.type[cell] = (byte) (v >> 12 & 3);
            this.level[cell] = (int) (saved[cell] >> 32);
            this.uniform[cell] = 0;
        }
        this.skyRow = (int) saved[count];
    }

    private static final int[] OFFSET_X = {0, -2, -1, 0, 1, -3, -2, -1, 1, -2, -1, 0, 1};
    private static final int[] OFFSET_Z = {0, -1, -1, -1, -1, 0, 0, 0, 0, 1, 1, 1, 1};

    /** NoiseBasedAquifer.computeFluid */
    private void status(final int cell) {
        final int x = this.centers[cell * 3];
        final int y = this.centers[cell * 3 + 1];
        final int z = this.centers[cell * 3 + 2];
        final Shared shared = this.shared;
        final int globalLevel = y < shared.bottom ? -54 : shared.seaLevel;
        final int globalType = y < shared.bottom ? LAVA : shared.fluid;
        int low = NONE;
        boolean present = false;
        for (int k = 0; k < 13; ++k) {
            final int surface = this.surface(x + OFFSET_X[k] * 16, z + OFFSET_Z[k] * 16);
            final int above = surface + 8;
            if (k == 0 && y - 12 > above) {
                this.level[cell] = globalLevel;
                this.type[cell] = (byte) globalType;
                return;
            }
            final boolean reaches = y + 12 > above;
            if ((reaches || k == 0) && shared.global(above) != AIR) {
                if (k == 0) {
                    present = true;
                }
                if (reaches) {
                    this.level[cell] = above < shared.bottom ? -54 : shared.seaLevel;
                    this.type[cell] = (byte) (above < shared.bottom ? LAVA : shared.fluid);
                    return;
                }
            }
            low = Math.min(low, surface);
        }
        final int level = this.levelOf(x, y, z, globalLevel, low, present);
        int type = globalType;
        if (level <= -10 && level != NOWHERE && globalType != LAVA
            && Math.abs(this.lava(Math.floorDiv(x, 64), Math.floorDiv(y, 40), Math.floorDiv(z, 64))) > 0.3) {
            type = LAVA;
        }
        this.level[cell] = level;
        this.type[cell] = (byte) type;
    }

    /** NoiseBasedAquifer.computeSurfaceLevel */
    private int levelOf(final int x, final int y, final int z, final int globalLevel, final int low, final boolean present) {
        final double some;
        final double all;
        if (this.erosion(x, y, z) < -0.225F && this.depth(x, y, z) > 0.9F) {
            some = -1.0;
            all = -1.0;
        } else {
            final double near = present ? clampedMap(low + 8 - y, 0.0, 64.0, 1.0, 0.0) : 0.0;
            final double flood = Support.clamp(this.flood(x, y, z), -1.0, 1.0);
            final double t = (near - 1.0) / (0.0 - 1.0);
            some = flood - (-0.8 + t * (0.4 - -0.8));
            all = flood - (-0.3 + t * (0.8 - -0.3));
        }
        if (all > 0.0) {
            return globalLevel;
        }
        if (some > 0.0) {
            final double spread = this.spread(Math.floorDiv(x, 16), Math.floorDiv(y, 40), Math.floorDiv(z, 16)) * 10.0;
            return Math.min(low, Math.floorDiv(y, 40) * 40 + 20 + net.minecraft.util.Mth.floor(spread / 3) * 3);
        }
        return NOWHERE;
    }

    private static double clampedMap(final double value, final double a, final double b, final double c, final double d) {
        final double t = (value - a) / (b - a);
        return t < 0.0 ? c : t > 1.0 ? d : c + t * (d - c);
    }

    private static double similar(final int a, final int b) {
        return 1.0 - Math.abs(b - a) / 25.0;
    }

    private int at(final int cell, final int y) {
        if (this.type[cell] == 0) {
            this.status(cell);
        }
        return y < this.level[cell] ? this.type[cell] : AIR;
    }

    private boolean equal(final int a, final int b) {
        return this.level[a] == this.level[b] && this.type[a] == this.type[b];
    }

    /** Whether the twelve cells that can be the nearest ones for a block have the same level. */
    private boolean uniform(final int first) {
        int known = this.uniform[first];
        if (known == 0) {
            known = 1;
            int top = NOWHERE;
            for (int q = 0; q < 12; ++q) {
                final int cell = first + (q & 1) + (q >> 1 & 1) * 3 + (q >> 2) * 9;
                if (this.type[cell] == 0) {
                    this.status(cell);
                }
                if (!this.equal(cell, first)) {
                    known = 2;
                }
                top = Math.max(top, this.level[cell]);
            }
            this.highest[first] = top;
            this.uniform[first] = (byte) known;
        }
        return known == 1;
    }

    private double barrierHere(final int x, final int y, final int z) {
        if (this.carving || !this.shared.barrierBetween) {
            return this.barrierAt(x, y, z);
        }
        final int dx = x - this.cx * 16;
        final int dz = z - this.cz * 16;
        final int dy = y - this.grid.minY();
        final int c = (dx / this.width * this.n1 + dz / this.width) * this.ny + dy / this.height;
        return this.barrier(c, (double) (dy % this.height) / this.height, (double) (dx % this.width) / this.width, (double) (dz % this.width) / this.width, x, y, z);
    }

    /** NoiseBasedAquifer.calculatePressure */
    private double pressure(final int x, final int y, final int z, final int a, final int b) {
        final int first = this.at(a, y);
        final int second = this.at(b, y);
        if (first == LAVA && second == WATER || first == WATER && second == LAVA) {
            return 2.0;
        }
        final int apart = Math.abs(this.level[a] - this.level[b]);
        if (apart == 0) {
            return 0.0;
        }
        final double above = y + 0.5 - 0.5 * (this.level[a] + this.level[b]);
        final double inside = apart / 2.0 - Math.abs(above);
        final double wall;
        if (above > 0.0) {
            final double v = 0.0 + inside;
            wall = v > 0.0 ? v / 1.5 : v / 2.5;
        } else {
            final double v = 3.0 + inside;
            wall = v > 0.0 ? v / 3.0 : v / 10.0;
        }
        double noise = 0.0;
        if (!(wall < -2.0) && !(wall > 2.0)) {
            if (this.barrier != this.barrier) {
                this.barrier = this.barrierHere(x, y, z);
            }
            noise = this.barrier;
        }
        return 2.0 * (noise + wall);
    }

    /** What is at a block without density, or 0 if the pressure between two aquifers makes a wall. Sets {@link #flow}. */
    final int substance(final int x, final int y, final int z, final double density) {
        this.flow = false;
        final Shared shared = this.shared;
        final int open = shared.global(y);
        if (open == LAVA || !shared.aquifers) {
            return open;
        }
        final int gridY = Math.floorDiv(y + 1, 12);
        final boolean overLava = y - 1 < shared.lavaTop;
        if (gridY - 1 >= this.skyRow && !overLava) {
            return open;
        }
        final int first = this.cell(x - 5 >> 4, gridY - 1, z - 5 >> 4);
        if (!overLava && this.uniform(first)) {
            return y < this.level[first] ? this.type[first] : AIR; // the same level all around: distances do not matter
        }
        return this.wall(first, x, y, z, density, ALL, 0, 12, overLava);
    }

    /** The centres that can be the nearest ones for a block, the last one of the original's loop first. The last number is that of no centre. */
    private static final int[] NEAR = new int[16];
    private static final int[] ALL = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11};

    static {
        int n = 12;
        for (int x = 0; x <= 1; ++x) {
            for (int y = 0; y <= 2; ++y) {
                for (int z = 0; z <= 1; ++z) {
                    NEAR[--n] = x + y * 9 + z * 3;
                }
            }
        }
    }

    // per part of a cell whose blocks have the same 12 centres
    private final int[] least = new int[12];
    private final int[] nears = new int[8 * 12];
    private final int[] nearCount = new int[8];
    private final int[] nearLevel = new int[8];
    private final int[] nearType = new int[8];

    /**
     * The same for a block of a cell of at most 8 layers above the lava, where not all aquifers are alike. Of the 12 centres those are left out that no block
     * with the same 12 can have among its four nearest, or that are so much further than the nearest one that they count for nothing: all that is asked of a
     * centre is whether it is less than 25 or 45 further than the first or the second one, which is less than 25 further itself.
     */
    private int substance(final int x0, final int y0, final int z0, final int ix, final int iy, final int iz, final double density) {
        final int x = x0 + ix;
        final int y = y0 + iy;
        final int z = z0 + iz;
        final int groupX = x0 - 5 >> 4;
        final int groupZ = z0 - 5 >> 4;
        final int gridY = Math.floorDiv(y0 + 1, 12);
        final int nextY = gridY * 12 + 11;
        final int gx = (x - 5 >> 4) - groupX;
        final int gy = y >= nextY ? 1 : 0;
        final int gz = (z - 5 >> 4) - groupZ;
        final int box = gx << 2 | gy << 1 | gz;
        final int first = this.cell(groupX + gx, gridY + gy - 1, groupZ + gz);
        this.flow = false;
        if (this.nearCount[box] == 0) {
            final int lastX = x0 + this.width - 1;
            final int lastZ = z0 + this.width - 1;
            final int nextX = groupX * 16 + 21;
            final int nextZ = groupZ * 16 + 21;
            this.nears(
                box, first, gx == 0 ? x0 : nextX, gx == 0 ? Math.min(lastX, nextX - 1) : lastX, gy == 0 ? y0 : nextY, gy == 0 ? Math.min(y0 + this.height, nextY) - 1 : y0 + this.height - 1,
                gz == 0 ? z0 : nextZ, gz == 0 ? Math.min(lastZ, nextZ - 1) : lastZ
            );
        }
        if (this.nearLevel[box] != NONE) {
            return y < this.nearLevel[box] ? this.nearType[box] : AIR;
        }
        return this.wall(first, x, y, z, density, this.nears, box * 12, this.nearCount[box], false);
    }

    private void nears(final int box, final int first, final int xa, final int xb, final int ya, final int yb, final int za, final int zb) {
        int k0 = NONE;
        int k1 = NONE;
        int k2 = NONE;
        int k3 = NONE;
        for (int n = 0; n < 12; ++n) {
            final int cell = (first + NEAR[n]) * 3;
            final int x = this.centers[cell];
            final int y = this.centers[cell + 1];
            final int z = this.centers[cell + 2];
            final int ax = Math.max(0, Math.max(xa - x, x - xb));
            final int ay = Math.max(0, Math.max(ya - y, y - yb));
            final int az = Math.max(0, Math.max(za - z, z - zb));
            this.least[n] = ax * ax + ay * ay + az * az;
            final int bx = Math.max(x - xa, xb - x);
            final int by = Math.max(y - ya, yb - y);
            final int bz = Math.max(z - za, zb - z);
            int k = bx * bx + by * by + bz * bz;
            int low = Math.min(k0, k);
            k = Math.max(k0, k);
            k0 = low;
            low = Math.min(k1, k);
            k = Math.max(k1, k);
            k1 = low;
            low = Math.min(k2, k);
            k = Math.max(k2, k);
            k2 = low;
            k3 = Math.min(k3, k);
        }
        final int limit = Math.min(k3, k0 + 70);
        int count = 0;
        int one = -1;
        int top = NOWHERE;
        boolean same = true;
        for (int n = 0; n < 12; ++n) {
            if (this.least[n] <= limit) {
                final int cell = first + NEAR[n];
                this.nears[box * 12 + count++] = n;
                if (this.type[cell] == 0) {
                    this.status(cell);
                }
                one = one < 0 ? cell : one;
                same &= this.equal(cell, one);
                top = Math.max(top, this.level[cell]);
            }
        }
        // the same questions as for the whole cell, for these alone
        this.nearCount[box] = count;
        this.nearLevel[box] = ya >= top + 6 ? NOWHERE : same ? this.level[one] : NONE;
        this.nearType[box] = this.type[one];
    }

    private int wall(
        final int first, final int x, final int y, final int z, final double density, final int[] nears, final int from, final int count, final boolean overLava
    ) {
        // the four nearest, the later one of the original's loop first if two are equally far
        final int[] centers = this.centers;
        int k0 = NONE;
        int k1 = NONE;
        int k2 = NONE;
        int k3 = NONE;
        for (int i = 0; i < count; ++i) {
            final int n = nears[from + i];
            final int cell = (first + NEAR[n]) * 3;
            final int dx = centers[cell] - x;
            final int dy = centers[cell + 1] - y;
            final int dz = centers[cell + 2] - z;
            int k = dx * dx + dy * dy + dz * dz << 4 | n;
            int low = Math.min(k0, k);
            k = Math.max(k0, k);
            k0 = low;
            low = Math.min(k1, k);
            k = Math.max(k1, k);
            k1 = low;
            low = Math.min(k2, k);
            k = Math.max(k2, k);
            k2 = low;
            k3 = Math.min(k3, k);
        }
        final int d0 = k0 >> 4;
        final int d1 = k1 >> 4;
        final int d2 = k2 >> 4;
        final int d3 = k3 >> 4;
        final int c0 = first + NEAR[k0 & 15];
        final int c1 = first + NEAR[k1 & 15];
        final int c2 = first + NEAR[k2 & 15];
        final int c3 = first + NEAR[k3 & 15];
        final int state = this.at(c0, y);
        final double near01 = similar(d0, d1);
        if (near01 <= 0.0) {
            if (near01 >= FLOW) {
                this.at(c1, y);
                this.flow = !this.equal(c0, c1);
            }
            return state;
        }
        if (state == WATER && overLava) {
            this.flow = true;
            return state;
        }
        this.barrier = Double.NaN;
        this.at(c1, y);
        if (density + near01 * this.pressure(x, y, z, c0, c1) > 0.0) {
            return STONE;
        }
        this.at(c2, y);
        final double near02 = similar(d0, d2);
        if (near02 > 0.0 && density + near01 * near02 * this.pressure(x, y, z, c0, c2) > 0.0) {
            return STONE;
        }
        final double near12 = similar(d1, d2);
        if (near12 > 0.0 && density + near01 * near12 * this.pressure(x, y, z, c1, c2) > 0.0) {
            return STONE;
        }
        this.flow = !this.equal(c0, c1) || near12 >= FLOW && !this.equal(c1, c2) || near02 >= FLOW && !this.equal(c0, c2);
        if (!this.flow && near02 >= FLOW && similar(d0, d3) >= FLOW) {
            this.at(c3, y);
            this.flow = !this.equal(c0, c3);
        }
        return state;
    }
}
