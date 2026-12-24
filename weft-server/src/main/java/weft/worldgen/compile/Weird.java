package weft.worldgen.compile;

/** The noise of a weird_scaled_sampler at a row of heights, once per rarity. Read-only. */
final class Weird {
    private static final double[] THREE = {0.75, 1.0, 1.5, 2.0};
    private static final double[] TWO = {0.5, 0.75, 1.0, 2.0, 3.0};

    private final int table;
    private final double[] rarities;
    private final Samples[] samples;

    Weird(final int table, final NoiseData noise, final double[] heights) {
        this.table = table;
        this.rarities = table == 3 ? THREE : TWO;
        this.samples = new Samples[this.rarities.length];
        for (int k = 0; k < this.samples.length; ++k) {
            final double rarity = this.rarities[k];
            this.samples[k] = Samples.of(noise, java.util.Arrays.stream(heights).map(y -> y / rarity).toArray());
        }
    }

    /** {@code value}: what decides the rarity, read at {@code from + height}. */
    static void column(final Weird w, final int x, final int z, final int[] runs, final double[] value, final int from, final double[] out, final int at, final double[] second, final int[] list) {
        long m0 = 0L;
        long m1 = 0L;
        long m2 = 0L;
        long m3 = 0L;
        long all = 0L;
        final double a = w.table == 3 ? -0.5 : -0.75;
        final double b = w.table == 3 ? 0.0 : -0.5;
        final double c = 0.5;
        final double d = w.table == 3 ? Double.POSITIVE_INFINITY : 0.75;
        for (int r = 1, end = runs[0] * 2; r < end; r += 2) {
            for (int i = runs[r], to = runs[r + 1]; i < to; ++i) {
                final double v = value[from + i];
                final long bit = 1L << i;
                all |= bit;
                m0 |= v < a ? bit : 0L;
                m1 |= v < b ? bit : 0L;
                m2 |= v < c ? bit : 0L;
                m3 |= v < d ? bit : 0L;
            }
        }
        part(w, 0, m0, x, z, list, out, at, second);
        part(w, 1, m1 & ~m0, x, z, list, out, at, second);
        part(w, 2, m2 & ~m1, x, z, list, out, at, second);
        if (w.table == 3) {
            part(w, 3, all & ~m2, x, z, list, out, at, second);
        } else {
            part(w, 3, m3 & ~m2, x, z, list, out, at, second);
            part(w, 4, all & ~m3, x, z, list, out, at, second);
        }
    }

    private static void part(final Weird w, final int k, final long mask, final int x, final int z, final int[] list, final double[] out, final int at, final double[] second) {
        if (mask == 0L) {
            return;
        }
        Kernels.runs(mask, list);
        final double rarity = w.rarities[k];
        Kernels.column(w.samples[k], x / rarity, z / rarity, list, out, at, second);
        for (int r = 1, end = list[0] * 2; r < end; r += 2) {
            for (int i = list[r], to = list[r + 1]; i < to; ++i) {
                out[at + i] = rarity * Math.abs(out[at + i]);
            }
        }
    }
}
