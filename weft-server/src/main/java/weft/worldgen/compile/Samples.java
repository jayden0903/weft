package weft.worldgen.compile;

import net.minecraft.util.Mth;

/** Some octaves at a fixed row of heights: everything that depends on the height alone. Read-only. */
final class Samples {
    final int mid;
    final Octave[] octaves;
    final double[] input;
    final double[] amplitude;
    final double[] value;
    final double factor;
    // per octave: grid cell, place in it for the gradients, and its smoothstep
    final int[][] gridY;
    final double[][] fracY;
    final double[][] smoothY;
    final boolean[] kept; // several heights are in one grid cell

    private Samples(final int mid, final Octave[] octaves, final double[] input, final double[] amplitude, final double[] value, final double factor, final int heights) {
        this.mid = mid;
        this.octaves = octaves;
        this.input = input;
        this.amplitude = amplitude;
        this.value = value;
        this.factor = factor;
        this.gridY = new int[octaves.length][heights];
        this.fracY = new double[octaves.length][heights];
        this.smoothY = new double[octaves.length][heights];
        this.kept = new boolean[octaves.length];
    }

    /** {@code y} is the second coordinate as the noise gets it. */
    static Samples of(final NoiseData noise, final double[] y) {
        final Samples s = new Samples(noise.mid, noise.octaves, noise.input, noise.amplitude, noise.value, noise.factor, y.length);
        for (int o = 0; o < s.octaves.length; ++o) {
            for (int i = 0; i < y.length; ++i) {
                s.set(o, i, Kernels.wrap(y[i] * noise.input[o]) + noise.octaves[o].y, 0.0, 0.0);
            }
        }
        s.finish();
        return s;
    }

    /** One of the three sums of the old blended noise: the place in the cell is smeared. {@code y} is what the first octave gets. */
    static Samples smeared(final Octave[] octaves, final double[] input, final double[] value, final double[] y, final double smear) {
        final double[] amplitude = new double[octaves.length];
        java.util.Arrays.fill(amplitude, 1.0);
        final Samples s = new Samples(octaves.length, octaves, input, amplitude, value, 1.0, y.length);
        for (int o = 0; o < octaves.length; ++o) {
            for (int i = 0; i < y.length; ++i) {
                s.set(o, i, Kernels.wrap(y[i] * input[o]) + octaves[o].y, smear * input[o], y[i] * input[o]);
            }
        }
        s.finish();
        return s;
    }

    private void set(final int octave, final int i, final double y, final double yScale, final double yMax) {
        final int grid = Mth.floor(y);
        final double frac = y - grid;
        double back = 0.0;
        if (yScale != 0.0) {
            back = Mth.floor((yMax >= 0.0 && yMax < frac ? yMax : frac) / yScale + 1.0E-7F) * yScale;
        }
        this.gridY[octave][i] = grid;
        this.fracY[octave][i] = frac - back;
        this.smoothY[octave][i] = Mth.smoothstep(frac);
    }

    private void finish() {
        for (int o = 0; o < this.octaves.length; ++o) {
            int cells = 1;
            for (int i = 1; i < this.gridY[o].length; ++i) {
                if (this.gridY[o][i] != this.gridY[o][i - 1]) {
                    ++cells;
                }
            }
            this.kept[o] = this.gridY[o].length >= cells * 3 / 2 && this.gridY[o].length > 1;
        }
    }
}
