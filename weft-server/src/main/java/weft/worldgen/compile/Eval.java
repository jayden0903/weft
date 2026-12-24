package weft.worldgen.compile;

import net.minecraft.world.level.levelgen.DensityFunction;

/** Calculates a node at one position without generated code: for tables, for samples and for comparisons. */
final class Eval {
    private Eval() {
    }

    static double gradient(final int y, final int fromY, final int toY, final double from, final double to) {
        final double delta = ((double) y - (double) fromY) / ((double) toY - (double) fromY);
        return delta < 0.0 ? from : delta > 1.0 ? to : from + delta * (to - from);
    }

    static double map(final Node.Op op, final double value) {
        return switch (op) {
            case ABS -> Math.abs(value);
            case SQUARE -> value * value;
            case CUBE -> value * value * value;
            case HALF -> value > 0.0 ? value : value * 0.5;
            case QUARTER -> value > 0.0 ? value : value * 0.25;
            case SQUEEZE -> {
                final double v = value < -1.0 ? -1.0 : Math.min(value, 1.0);
                yield v / 2.0 - v * v * v / 24.0;
            }
            default -> throw new IllegalArgumentException(op.name());
        };
    }

    static double rarity(final int table, final double value) {
        return table == 3 ? (value < -0.5 ? 0.75 : value < 0.0 ? 1.0 : value < 0.5 ? 1.5 : 2.0)
            : value < -0.75 ? 0.5 : value < -0.5 ? 0.75 : value < 0.5 ? 1.0 : value < 0.75 ? 2.0 : 3.0;
    }

    /** Position kind 1 (flat caches) is taken as fx, fy, fz. */
    static double at(final Node n, final int x, final int y, final int z, final int fx, final int fy, final int fz) {
        return switch (n.op) {
            case CONST -> n.a;
            case X -> n.a == 0 ? x : fx;
            case Y -> n.a == 0 ? y : fy;
            case Z -> n.a == 0 ? z : fz;
            case GRADIENT -> gradient((int) at(n.in[0], x, y, z, fx, fy, fz), (int) n.a, (int) n.b, n.c, n.d);
            case NOISE -> Kernels.point((NoiseData) n.ref, at(n.in[0], x, y, z, fx, fy, fz), at(n.in[1], x, y, z, fx, fy, fz), at(n.in[2], x, y, z, fx, fy, fz));
            case BLENDED -> ((BlendedData) n.ref).at((int) at(n.in[0], x, y, z, fx, fy, fz), (int) at(n.in[1], x, y, z, fx, fy, fz), (int) at(n.in[2], x, y, z, fx, fy, fz));
            case ISLANDS -> ((IslandData) n.ref).at((int) at(n.in[0], x, y, z, fx, fy, fz), (int) at(n.in[1], x, y, z, fx, fy, fz));
            case OPAQUE -> opaque((DensityFunction) n.ref, (int) at(n.in[0], x, y, z, fx, fy, fz), (int) at(n.in[1], x, y, z, fx, fy, fz), (int) at(n.in[2], x, y, z, fx, fy, fz));
            case SPLINE -> {
                final float[] coordinates = new float[n.in.length];
                for (int i = 0; i < coordinates.length; ++i) {
                    coordinates[i] = (float) at(n.in[i], x, y, z, fx, fy, fz);
                }
                yield ((SplineData) n.ref).at(coordinates);
            }
            case WEIRD -> {
                final double rarity = rarity((int) n.a, at(n.in[0], x, y, z, fx, fy, fz));
                yield rarity * Math.abs(Kernels.point((NoiseData) n.ref, at(n.in[1], x, y, z, fx, fy, fz) / rarity, at(n.in[2], x, y, z, fx, fy, fz) / rarity, at(n.in[3], x, y, z, fx, fy, fz) / rarity));
            }
            case TIMES -> at(n.in[0], x, y, z, fx, fy, fz) * n.a;
            case PLUS -> at(n.in[0], x, y, z, fx, fy, fz) + n.a;
            case ADD -> at(n.in[0], x, y, z, fx, fy, fz) + at(n.in[1], x, y, z, fx, fy, fz);
            case MUL -> {
                final double first = at(n.in[0], x, y, z, fx, fy, fz);
                yield first == 0.0 ? 0.0 : first * at(n.in[1], x, y, z, fx, fy, fz);
            }
            case MIN -> {
                final double first = at(n.in[0], x, y, z, fx, fy, fz);
                yield first < n.a ? first : Math.min(first, at(n.in[1], x, y, z, fx, fy, fz));
            }
            case MAX -> {
                final double first = at(n.in[0], x, y, z, fx, fy, fz);
                yield first > n.a ? first : Math.max(first, at(n.in[1], x, y, z, fx, fy, fz));
            }
            case ABS, SQUARE, CUBE, HALF, QUARTER, SQUEEZE -> map(n.op, at(n.in[0], x, y, z, fx, fy, fz));
            case CLAMP -> {
                final double value = at(n.in[0], x, y, z, fx, fy, fz);
                yield value < n.a ? n.a : Math.min(value, n.b);
            }
            case RANGE -> {
                final double value = at(n.in[0], x, y, z, fx, fy, fz);
                yield value >= n.a && value < n.b ? at(n.in[1], x, y, z, fx, fy, fz) : at(n.in[2], x, y, z, fx, fy, fz);
            }
            case FLAT, CORNERS, CELL, ONCE, SINGLE, CORNER_VALUE, FLAT_VALUE -> throw new IllegalStateException(n.toString());
        };
    }

    /** A function that is not known, called as it is. */
    static double opaque(final DensityFunction function, final int x, final int y, final int z) {
        return function.compute(new DensityFunction.SinglePointContext(x, y, z));
    }
}
