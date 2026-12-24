package weft.worldgen.compile;

import net.minecraft.world.level.levelgen.DensityFunction;

/** What generated code calls. */
final class Support {
    private Support() {
    }

    static double gradient(final int y, final int fromY, final int toY, final double from, final double to) {
        return Eval.gradient(y, fromY, toY, from, to);
    }

    static double point(final NoiseData noise, final double x, final double y, final double z) {
        return Kernels.point(noise, x, y, z);
    }

    static double blended(final BlendedData noise, final int x, final int y, final int z) {
        return noise.at(x, y, z);
    }

    static double islands(final IslandData islands, final int x, final int z, final Filler filler) {
        return islands.at(x, z, filler.islands());
    }

    static double opaque(final DensityFunction function, final int x, final int y, final int z) {
        return Eval.opaque(function, x, y, z);
    }

    static double weird(final NoiseData noise, final double value, final int x, final int y, final int z, final int table) {
        final double rarity = Eval.rarity(table, value);
        return rarity * Math.abs(Kernels.point(noise, x / rarity, y / rarity, z / rarity));
    }

    /** A function that is not known at heights of a column. */
    static void column(final DensityFunction function, final int x, final int z, final int minY, final int stepY, final int[] runs, final double[] out, final int at) {
        for (int r = 1, end = runs[0] * 2; r < end; r += 2) {
            for (int i = runs[r], to = runs[r + 1]; i < to; ++i) {
                out[at + i] = Eval.opaque(function, x, minY + i * stepY, z);
            }
        }
    }

    static long test(final double value, final double a, final double b, final int greater) {
        return (greater != 0 ? value > a : value >= a && value < b) ? -1L : 0L;
    }

    /** Between two places of a spline: position in between, values, slopes times distance. */
    static float bend(final float t, final float a, final float b, final float slopeA, final float slopeB) {
        final float c = slopeA - (b - a);
        final float d = slopeB + (b - a);
        return a + t * (b - a) + t * (1.0F - t) * (c + t * (d - c));
    }

    static double clamp(final double value, final double min, final double max) {
        return value < min ? min : Math.min(value, max);
    }

    static double cube(final double value) {
        return value * value * value;
    }

    static double half(final double value) {
        return value > 0.0 ? value : value * 0.5;
    }

    static double quarter(final double value) {
        return value > 0.0 ? value : value * 0.25;
    }

    static double squeeze(final double value) {
        final double v = value < -1.0 ? -1.0 : Math.min(value, 1.0);
        return v / 2.0 - v * v * v / 24.0;
    }
}
