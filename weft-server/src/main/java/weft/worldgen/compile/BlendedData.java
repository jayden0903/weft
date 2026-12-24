package weft.worldgen.compile;

/** The old blended noise (BlendedNoise): one noise decides between two others. Read-only. */
public final class BlendedData {
    private final Octave[] main;
    private final Octave[] low;
    private final Octave[] high;
    private final double xz;
    private final double y;
    private final double xzFactor;
    private final double yFactor;
    private final double smear;
    final double bound;

    /** Octaves from the highest frequency on, null where there is none. */
    public BlendedData(final Octave[] main, final Octave[] low, final Octave[] high, final double xz, final double y, final double xzFactor, final double yFactor, final double smearScale) {
        this.main = main;
        this.low = low;
        this.high = high;
        this.xz = xz;
        this.y = y;
        this.xzFactor = xzFactor;
        this.yFactor = yFactor;
        this.smear = y * smearScale;
        double sum = 0.0;
        for (int i = 0; i < low.length; ++i) {
            // here the distance along y belongs to another height than the weights and is up to 1, or a little more; at most 1.5353, see NoiseData.MOST
            sum += (1.56 + 2.0E-7 * Math.abs(this.smear) / (1 << i)) * (1 << i);
        }
        this.bound = sum / 512.0 / 128.0 * (1.0 + 1.0E-9);
    }

    /** The noise at a row of heights. */
    static final class Row {
        final double xz;
        final double xzFactor;
        final Samples main;
        final Samples low;
        final Samples high;

        private Row(final double xz, final double xzFactor, final Samples main, final Samples low, final Samples high) {
            this.xz = xz;
            this.xzFactor = xzFactor;
            this.main = main;
            this.low = low;
            this.high = high;
        }
    }

    Row row(final int[] heights) {
        final double[] y = new double[heights.length];
        final double[] yMain = new double[heights.length];
        for (int i = 0; i < y.length; ++i) {
            y[i] = heights[i] * this.y;
            yMain[i] = y[i] / this.yFactor;
        }
        return new Row(this.xz, this.xzFactor, samples(this.main, yMain, this.smear / this.yFactor), samples(this.low, y, this.smear), samples(this.high, y, this.smear));
    }

    private static Samples samples(final Octave[] octaves, final double[] y, final double smear) {
        int count = 0;
        for (final Octave octave : octaves) {
            count += octave == null ? 0 : 1;
        }
        final Octave[] there = new Octave[count];
        final double[] input = new double[count];
        final double[] value = new double[count];
        double f = 1.0;
        int n = 0;
        for (final Octave octave : octaves) {
            if (octave != null) {
                there[n] = octave;
                input[n] = f;
                value[n++] = 1.0 / f; // a power of two: the same as the division
            }
            f /= 2.0;
        }
        return Samples.smeared(there, input, value, y, smear);
    }

    double at(final int x, final int y, final int z) {
        final double[] out = new double[1];
        column(this.row(new int[]{y}), x, z, new int[]{1, 0, 1}, out, 0, new Work());
        return out[0];
    }

    /** Memory of one thread. */
    static final class Work {
        final double[] a = new double[64];
        final double[] b = new double[64];
        final double[] c = new double[64];
        final int[] runs = new int[66];
    }

    static void column(final Row row, final int blockX, final int blockZ, final int[] runs, final double[] out, final int at, final Work work) {
        final double x = blockX * row.xz;
        final double z = blockZ * row.xz;
        final double[] main = work.a;
        final double[] low = work.b;
        final double[] high = work.c;
        Kernels.sum(row.main, 0, row.main.octaves.length, x / row.xzFactor, z / row.xzFactor, runs, main, 0);
        long needLow = 0L;
        long needHigh = 0L;
        for (int r = 1, end = runs[0] * 2; r < end; r += 2) {
            for (int i = runs[r], to = runs[r + 1]; i < to; ++i) {
                final double v = (main[i] / 10.0 + 1.0) / 2.0;
                main[i] = v;
                low[i] = 0.0;
                high[i] = 0.0;
                needLow |= v >= 1.0 ? 0L : 1L << i;
                needHigh |= v <= 0.0 ? 0L : 1L << i;
            }
        }
        final int[] list = work.runs;
        if (needLow != 0L) {
            Kernels.runs(needLow, list);
            Kernels.sum(row.low, 0, row.low.octaves.length, x, z, list, low, 0);
        }
        if (needHigh != 0L) {
            Kernels.runs(needHigh, list);
            Kernels.sum(row.high, 0, row.high.octaves.length, x, z, list, high, 0);
        }
        for (int r = 1, end = runs[0] * 2; r < end; r += 2) {
            for (int i = runs[r], to = runs[r + 1]; i < to; ++i) {
                final double v = main[i];
                final double from = low[i] / 512.0;
                final double to1 = high[i] / 512.0;
                out[at + i] = (v < 0.0 ? from : v > 1.0 ? to1 : from + v * (to1 - from)) / 128.0;
            }
        }
    }
}
