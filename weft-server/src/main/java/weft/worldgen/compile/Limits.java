package weft.worldgen.compile;

/** Bounds of what a node can return, on the safe side: rounding included, unlimited where nothing is known. */
final class Limits {
    private static final double INF = Double.POSITIVE_INFINITY;
    private static final double[] UNLIMITED = {-INF, INF};
    /** No block is further away from 0 than this along x and z, nor along y. */
    private static final double FAR = 1 << 26;
    private static final double HIGH = 1 << 13;

    private Limits() {
    }

    static double[] of(final Node n) {
        final Node p = n.in.length > 0 ? n.in[0] : null;
        final Node q = n.in.length > 1 ? n.in[1] : null;
        if (n.op != Node.Op.RANGE && n.op != Node.Op.WEIRD) {
            // what can be infinite can also be no number, and that passes through every limit
            for (final Node input : n.in) {
                if (input.lo == -INF || input.hi == INF) {
                    return UNLIMITED;
                }
            }
        }
        return switch (n.op) {
            case CONST -> n.a == n.a ? new double[]{n.a, n.a} : UNLIMITED;
            case X, Z -> new double[]{-FAR, FAR};
            case Y -> new double[]{-HIGH, HIGH};
            case GRADIENT -> n.a == n.b ? UNLIMITED : wide(Math.min(n.c, n.d), Math.max(n.c, n.d));
            case NOISE -> near(n.in) ? wide(-((NoiseData) n.ref).bound, ((NoiseData) n.ref).bound) : UNLIMITED;
            case BLENDED -> wide(-((BlendedData) n.ref).bound, ((BlendedData) n.ref).bound);
            case ISLANDS -> new double[]{-0.84375, 0.5625};
            case SPLINE -> ((SplineData) n.ref).limits(n.in);
            case OPAQUE -> UNLIMITED;
            case WEIRD -> wide(0.0, 3.0 * ((NoiseData) n.ref).bound); // block positions, divided by 0.5 at least: always near
            case TIMES -> n.a >= 0.0 ? wide(mul(p.lo, n.a), mul(p.hi, n.a)) : wide(mul(p.hi, n.a), mul(p.lo, n.a));
            case PLUS -> wide(p.lo + n.a, p.hi + n.a);
            case ADD -> wide(p.lo + q.lo, p.hi + q.hi);
            case MUL -> product(p, q);
            case MIN -> new double[]{Math.min(p.lo, q.lo), n.a == -INF ? Math.min(p.hi, q.hi) : p.hi};
            case MAX -> new double[]{n.a == INF ? Math.max(p.lo, q.lo) : p.lo, Math.max(p.hi, q.hi)};
            case ABS -> new double[]{p.lo >= 0.0 ? p.lo : p.hi <= 0.0 ? -p.hi : 0.0, Math.max(Math.abs(p.lo), Math.abs(p.hi))};
            case SQUARE -> {
                final double low = p.lo >= 0.0 ? p.lo : p.hi <= 0.0 ? -p.hi : 0.0;
                final double high = Math.max(Math.abs(p.lo), Math.abs(p.hi));
                yield wide(low * low, high * high);
            }
            case CUBE -> wide(p.lo * p.lo * p.lo, p.hi * p.hi * p.hi);
            case HALF -> wide(p.lo > 0.0 ? p.lo : p.lo * 0.5, p.hi > 0.0 ? p.hi : p.hi * 0.5);
            case QUARTER -> wide(p.lo > 0.0 ? p.lo : p.lo * 0.25, p.hi > 0.0 ? p.hi : p.hi * 0.25);
            case SQUEEZE -> wide(Eval.map(Node.Op.SQUEEZE, p.lo), Eval.map(Node.Op.SQUEEZE, p.hi));
            case CLAMP -> n.a <= n.b ? new double[]{Math.max(n.a, Math.min(p.lo, n.b)), Math.min(n.b, Math.max(p.hi, n.a))} : new double[]{n.b, n.a};
            case RANGE -> new double[]{Math.min(q.lo, n.in[2].lo), Math.max(q.hi, n.in[2].hi)};
            case CORNERS, CELL -> wide(Math.min(p.lo, 0.0), Math.max(p.hi, 0.0)); // before the first cell the game answers 0
            case FLAT, ONCE, SINGLE -> wide(p.lo, p.hi);
            case CORNER_VALUE, FLAT_VALUE -> wide(n.b, n.c);
        };
    }

    /** A noise is only bounded while the position is so small that its fraction is one. */
    private static boolean near(final Node[] position) {
        for (final Node node : position) {
            if (!(node.lo > -1.0E15 && node.hi < 1.0E15)) {
                return false;
            }
        }
        return true;
    }

    private static double mul(final double a, final double b) {
        return a == 0.0 || b == 0.0 ? 0.0 : a * b;
    }

    private static double[] product(final Node p, final Node q) {
        final double a = mul(p.lo, q.lo);
        final double b = mul(p.lo, q.hi);
        final double c = mul(p.hi, q.lo);
        final double d = mul(p.hi, q.hi);
        return wide(Math.min(Math.min(a, b), Math.min(c, d)), Math.max(Math.max(a, b), Math.max(c, d)));
    }

    static double[] wide(final double lo, final double hi) {
        if (lo != lo || hi != hi) {
            return UNLIMITED;
        }
        final double slack = Math.max(Math.abs(lo), Math.abs(hi)) * 1.0E-12;
        return slack == INF ? new double[]{lo, hi} : new double[]{lo == 0.0 ? 0.0 : lo - slack, hi == 0.0 ? 0.0 : hi + slack};
    }
}
