package weft.worldgen.compile;

/** A noise of the game (NormalNoise): two sums of octaves. Read-only. */
public final class NoiseData {
    final int mid; // octaves of the first sum
    final Octave[] octaves;
    final double[] input; // factor of the position; for the second sum with the 1.018 in it, which is exact because the rest is a power of two
    final double[] amplitude;
    final double[] value;
    final double factor;
    final double bound;

    /**
     * An octave is an average, over the corners of a grid cell, of the distance to the corner along two of the three directions. The two larger distances give
     * at most 1.0364 on a grid of 201^3 places, and between two of them it changes by less than the rest.
     */
    static final double MOST = 1.06;

    public NoiseData(final int mid, final Octave[] octaves, final double[] input, final double[] amplitude, final double[] value, final double factor) {
        this.mid = mid;
        this.octaves = octaves;
        this.input = input;
        this.amplitude = amplitude;
        this.value = value;
        this.factor = factor;
        double sum = 0.0;
        for (int i = 0; i < octaves.length; ++i) {
            sum += Math.abs(amplitude[i]) * value[i] * MOST;
        }
        this.bound = Math.abs(sum * factor) * (1.0 + 1.0E-9);
    }
}
