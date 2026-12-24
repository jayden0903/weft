package weft.worldgen.compile;

/**
 * Perlin noise over plain arrays, for one position and for a column of heights. The same operations in the same order as ImprovedNoise,
 * PerlinNoise, NormalNoise and BlendedNoise.
 *
 * <p>{@code runs} says which heights are wanted: how many runs, then first and behind-last of each. Results go to {@code at + height}.</p>
 */
final class Kernels {
    // gradients of two grid corners that are neighbours in z, see Octave.gradients
    private static final double[] GX = new double[512];
    private static final double[] GY = new double[512];
    private static final double[] GZ = new double[512];

    static {
        final double[] x = {1, -1, 1, -1, 1, -1, 1, -1, 0, 0, 0, 0, 1, 0, -1, 0};
        final double[] y = {1, 1, -1, -1, 0, 0, 0, 0, 1, -1, 1, -1, 1, -1, 1, -1};
        final double[] z = {0, 0, 0, 0, 1, 1, -1, -1, 1, 1, -1, -1, 0, 1, 0, -1};
        for (int i = 0; i < 512; ++i) {
            final int gradient = (i & 1) == 0 ? i >> 1 & 15 : i >> 5;
            GX[i] = x[gradient];
            GY[i] = y[gradient];
            GZ[i] = z[gradient];
        }
    }

    private Kernels() {
    }

    static double wrap(final double value) {
        if (value > -1.6E7 && value < 1.6E7) {
            return value; // what the division below ends in
        }
        final double q = value / 3.3554432E7 + 0.5;
        final long l = (long) q;
        return value - (q < l ? l - 1L : l) * 3.3554432E7;
    }

    private static int floor(final double value) {
        final int i = (int) value;
        return value < i ? i - 1 : i;
    }

    private static double smooth(final double t) {
        return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
    }

    // ---- one position

    static double point(final NoiseData noise, final double x, final double y, final double z) {
        final int mid = noise.mid;
        final int end = noise.octaves.length;
        double first = 0.0;
        double second = 0.0;
        for (int o = 0; o < mid; ++o) {
            final double f = noise.input[o];
            final Octave octave = noise.octaves[o];
            first += noise.amplitude[o] * octave(octave, wrap(x * f) + octave.x, wrap(y * f) + octave.y, wrap(z * f) + octave.z) * noise.value[o];
        }
        for (int o = mid; o < end; ++o) {
            final double f = noise.input[o];
            final Octave octave = noise.octaves[o];
            second += noise.amplitude[o] * octave(octave, wrap(x * f) + octave.x, wrap(y * f) + octave.y, wrap(z * f) + octave.z) * noise.value[o];
        }
        return (first + second) * noise.factor;
    }

    private static double octave(final Octave octave, final double x, final double y, final double z) {
        final int gridY = floor(y);
        final double fracY = y - gridY;
        return octave(octave, x, gridY, fracY, smooth(fracY), z);
    }

    /** At one of the heights of a table. */
    static double level(final Samples s, final double x, final int i, final double z) {
        final int mid = s.mid;
        final int end = s.octaves.length;
        double first = 0.0;
        double second = 0.0;
        for (int o = 0; o < mid; ++o) {
            final double f = s.input[o];
            final Octave octave = s.octaves[o];
            first += s.amplitude[o] * octave(octave, wrap(x * f) + octave.x, s.gridY[o][i], s.fracY[o][i], s.smoothY[o][i], wrap(z * f) + octave.z) * s.value[o];
        }
        for (int o = mid; o < end; ++o) {
            final double f = s.input[o];
            final Octave octave = s.octaves[o];
            second += s.amplitude[o] * octave(octave, wrap(x * f) + octave.x, s.gridY[o][i], s.fracY[o][i], s.smoothY[o][i], wrap(z * f) + octave.z) * s.value[o];
        }
        return (first + second) * s.factor;
    }

    static double octave(final Octave octave, final double x, final int gridY, final double y0, final double sy, final double z) {
        final short[] p = octave.pairs;
        final byte[] g = octave.gradients;
        final int mask = p.length - 1; // 255, and the JIT compiler sees that no index can be outside
        final int maskG = g.length - 1;
        final int gridX = floor(x);
        final int gridZ = floor(z);
        final double x0 = x - gridX;
        final double z0 = z - gridZ;
        final double x1 = x0 - 1.0;
        final double y1 = y0 - 1.0;
        final double z1 = z0 - 1.0;
        final double sx = smooth(x0);
        final double sz = smooth(z0);
        final int a = p[gridX & mask];
        final int c0 = p[(a & 255) + gridY & mask];
        final int c1 = p[(a >> 8 & 255) + gridY & mask];
        final int h00 = (g[c0 + gridZ & maskG] & 255) << 1;
        final int h01 = (g[(c0 >> 8) + gridZ & maskG] & 255) << 1;
        final int h10 = (g[c1 + gridZ & maskG] & 255) << 1;
        final int h11 = (g[(c1 >> 8) + gridZ & maskG] & 255) << 1;
        final double d000 = GX[h00] * x0 + GY[h00] * y0 + GZ[h00] * z0;
        final double d100 = GX[h10] * x1 + GY[h10] * y0 + GZ[h10] * z0;
        final double d010 = GX[h01] * x0 + GY[h01] * y1 + GZ[h01] * z0;
        final double d110 = GX[h11] * x1 + GY[h11] * y1 + GZ[h11] * z0;
        final double d001 = GX[h00 + 1] * x0 + GY[h00 + 1] * y0 + GZ[h00 + 1] * z1;
        final double d101 = GX[h10 + 1] * x1 + GY[h10 + 1] * y0 + GZ[h10 + 1] * z1;
        final double d011 = GX[h01 + 1] * x0 + GY[h01 + 1] * y1 + GZ[h01 + 1] * z1;
        final double d111 = GX[h11 + 1] * x1 + GY[h11 + 1] * y1 + GZ[h11 + 1] * z1;
        final double e00 = d000 + sx * (d100 - d000);
        final double e10 = d010 + sx * (d110 - d010);
        final double e01 = d001 + sx * (d101 - d001);
        final double e11 = d011 + sx * (d111 - d011);
        final double f0 = e00 + sy * (e10 - e00);
        final double f1 = e01 + sy * (e11 - e01);
        return f0 + sz * (f1 - f0);
    }

    // ---- a column

    /** A noise at the wanted heights. */
    static void column(final Samples s, final double x, final double z, final int[] runs, final double[] out, final int at, final double[] second) {
        sum(s, 0, s.mid, x, z, runs, out, at);
        sum(s, s.mid, s.octaves.length, x, z, runs, second, 0);
        final double factor = s.factor;
        for (int r = 1, end = runs[0] * 2; r < end; r += 2) {
            for (int i = runs[r], to = runs[r + 1]; i < to; ++i) {
                out[at + i] = (out[at + i] + second[i]) * factor;
            }
        }
    }

    static void sum(final Samples s, final int from, final int to, final double x, final double z, final int[] runs, final double[] sum, final int at) {
        for (int r = 1, end = runs[0] * 2; r < end; r += 2) {
            for (int i = runs[r], last = runs[r + 1]; i < last; ++i) {
                sum[at + i] = 0.0;
            }
        }
        for (int o = from; o < to; ++o) {
            final double f = s.input[o];
            final Octave octave = s.octaves[o];
            final double px = wrap(x * f) + octave.x;
            final double pz = wrap(z * f) + octave.z;
            if (s.kept[o]) {
                kept(octave.pairs, octave.gradients, px, pz, s.gridY[o], s.fracY[o], s.smoothY[o], runs, s.amplitude[o], s.value[o], sum, at);
            } else {
                each(octave.pairs, octave.gradients, px, pz, s.gridY[o], s.fracY[o], s.smoothY[o], runs, s.amplitude[o], s.value[o], sum, at);
            }
        }
    }

    /** One octave at the wanted heights, added to the sum. */
    private static void each(final short[] p, final byte[] g, final double x, final double z, final int[] gridsY, final double[] fracsY, final double[] smoothsY,
                             final int[] runs, final double amplitude, final double value, final double[] sum, final int at) {
        final int mask = p.length - 1;
        final int maskG = g.length - 1;
        final int gridX = floor(x);
        final int gridZ = floor(z);
        final double x0 = x - gridX;
        final double z0 = z - gridZ;
        final double x1 = x0 - 1.0;
        final double z1 = z0 - 1.0;
        final double sx = smooth(x0);
        final double sz = smooth(z0);
        final int a = p[gridX & mask];
        final int a0 = a & 255;
        final int a1 = a >> 8 & 255;
        for (int r = 1, end = runs[0] * 2; r < end; r += 2) {
            for (int i = runs[r], to = runs[r + 1]; i < to; ++i) {
                final int gridY = gridsY[i];
                final double y0 = fracsY[i];
                final double y1 = y0 - 1.0;
                final double sy = smoothsY[i];
                final int c0 = p[a0 + gridY & mask];
                final int c1 = p[a1 + gridY & mask];
                final int h00 = (g[c0 + gridZ & maskG] & 255) << 1;
                final int h01 = (g[(c0 >> 8) + gridZ & maskG] & 255) << 1;
                final int h10 = (g[c1 + gridZ & maskG] & 255) << 1;
                final int h11 = (g[(c1 >> 8) + gridZ & maskG] & 255) << 1;
                final double d000 = GX[h00] * x0 + GY[h00] * y0 + GZ[h00] * z0;
                final double d100 = GX[h10] * x1 + GY[h10] * y0 + GZ[h10] * z0;
                final double d010 = GX[h01] * x0 + GY[h01] * y1 + GZ[h01] * z0;
                final double d110 = GX[h11] * x1 + GY[h11] * y1 + GZ[h11] * z0;
                final double d001 = GX[h00 + 1] * x0 + GY[h00 + 1] * y0 + GZ[h00 + 1] * z1;
                final double d101 = GX[h10 + 1] * x1 + GY[h10 + 1] * y0 + GZ[h10 + 1] * z1;
                final double d011 = GX[h01 + 1] * x0 + GY[h01 + 1] * y1 + GZ[h01 + 1] * z1;
                final double d111 = GX[h11 + 1] * x1 + GY[h11 + 1] * y1 + GZ[h11 + 1] * z1;
                final double e00 = d000 + sx * (d100 - d000);
                final double e10 = d010 + sx * (d110 - d010);
                final double e01 = d001 + sx * (d101 - d001);
                final double e11 = d011 + sx * (d111 - d011);
                final double f0 = e00 + sy * (e10 - e00);
                final double f1 = e01 + sy * (e11 - e01);
                sum[at + i] += amplitude * (f0 + sz * (f1 - f0)) * value;
            }
        }
    }

    /** The same for octaves of low frequency, where several heights lie in one cell of the grid: its gradients are looked up once. */
    private static void kept(final short[] p, final byte[] g, final double x, final double z, final int[] gridsY, final double[] fracsY, final double[] smoothsY,
                             final int[] runs, final double amplitude, final double value, final double[] sum, final int at) {
        final int mask = p.length - 1;
        final int maskG = g.length - 1;
        final int gridX = floor(x);
        final int gridZ = floor(z);
        final double x0 = x - gridX;
        final double z0 = z - gridZ;
        final double x1 = x0 - 1.0;
        final double z1 = z0 - 1.0;
        final double sx = smooth(x0);
        final double sz = smooth(z0);
        final int a = p[gridX & mask];
        final int a0 = a & 255;
        final int a1 = a >> 8 & 255;
        int last = Integer.MIN_VALUE;
        double ax = 0, bx = 0, cx = 0, dx = 0, ex = 0, fx = 0, gx = 0, hx = 0;
        double ay = 0, by = 0, cy = 0, dy = 0, ey = 0, fy = 0, gy = 0, hy = 0;
        double az = 0, bz = 0, cz = 0, dz = 0, ez = 0, fz = 0, gz = 0, hz = 0;
        for (int r = 1, end = runs[0] * 2; r < end; r += 2) {
            for (int i = runs[r], to = runs[r + 1]; i < to; ++i) {
                final int gridY = gridsY[i];
                if (gridY != last) {
                    last = gridY;
                    final int c0 = p[a0 + gridY & mask];
                    final int c1 = p[a1 + gridY & mask];
                    final int h00 = (g[c0 + gridZ & maskG] & 255) << 1;
                    final int h01 = (g[(c0 >> 8) + gridZ & maskG] & 255) << 1;
                    final int h10 = (g[c1 + gridZ & maskG] & 255) << 1;
                    final int h11 = (g[(c1 >> 8) + gridZ & maskG] & 255) << 1;
                    ax = GX[h00] * x0;
                    bx = GX[h10] * x1;
                    cx = GX[h01] * x0;
                    dx = GX[h11] * x1;
                    ex = GX[h00 + 1] * x0;
                    fx = GX[h10 + 1] * x1;
                    gx = GX[h01 + 1] * x0;
                    hx = GX[h11 + 1] * x1;
                    ay = GY[h00];
                    by = GY[h10];
                    cy = GY[h01];
                    dy = GY[h11];
                    ey = GY[h00 + 1];
                    fy = GY[h10 + 1];
                    gy = GY[h01 + 1];
                    hy = GY[h11 + 1];
                    az = GZ[h00] * z0;
                    bz = GZ[h10] * z0;
                    cz = GZ[h01] * z0;
                    dz = GZ[h11] * z0;
                    ez = GZ[h00 + 1] * z1;
                    fz = GZ[h10 + 1] * z1;
                    gz = GZ[h01 + 1] * z1;
                    hz = GZ[h11 + 1] * z1;
                }
                final double y0 = fracsY[i];
                final double y1 = y0 - 1.0;
                final double sy = smoothsY[i];
                final double d000 = ax + ay * y0 + az;
                final double d100 = bx + by * y0 + bz;
                final double d010 = cx + cy * y1 + cz;
                final double d110 = dx + dy * y1 + dz;
                final double d001 = ex + ey * y0 + ez;
                final double d101 = fx + fy * y0 + fz;
                final double d011 = gx + gy * y1 + gz;
                final double d111 = hx + hy * y1 + hz;
                final double e00 = d000 + sx * (d100 - d000);
                final double e10 = d010 + sx * (d110 - d010);
                final double e01 = d001 + sx * (d101 - d001);
                final double e11 = d011 + sx * (d111 - d011);
                final double f0 = e00 + sy * (e10 - e00);
                final double f1 = e01 + sy * (e11 - e01);
                sum[at + i] += amplitude * (f0 + sz * (f1 - f0)) * value;
            }
        }
    }

    // ---- lists of heights

    /** The runs of set bits. */
    static void runs(long mask, final int[] runs) {
        int n = 0;
        while (mask != 0L) {
            final int from = Long.numberOfTrailingZeros(mask);
            final long rest = ~(mask >>> from);
            final int length = rest == 0L ? 64 : Long.numberOfTrailingZeros(rest);
            runs[2 * n + 1] = from;
            runs[2 * n + 2] = from + length;
            ++n;
            mask = from + length >= 64 ? 0L : mask & -1L << from + length;
        }
        runs[0] = n;
    }
}
