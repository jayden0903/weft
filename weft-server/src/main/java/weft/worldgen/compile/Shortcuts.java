package weft.worldgen.compile;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Bounds of a function from its cheap parts: each noise is replaced by the most it can be. All steps of a function round the same way for a bound as for
 * the value, and rounding keeps the order of two numbers, so the bounds are safe to the last bit. Where a bound says that the exact value makes no
 * difference, nobody has to calculate the noises.
 */
final class Shortcuts {
    /** At a corner: some value below 0. The exact one has to be calculated if a cell needs it. */
    static final double UNKNOWN = Double.NEGATIVE_INFINITY;

    private final Node.Pool pool;
    private final Map<Node, Node> lower = new IdentityHashMap<>();
    private final Map<Node, Node> upper = new IdentityHashMap<>();
    private final Map<Node, Boolean> cheap = new IdentityHashMap<>();

    private final int corners;

    Shortcuts(final Node.Pool pool) {
        this(pool, 0);
    }

    /**
     * @param corners if it is not 0: bounds for a whole cell of a function with that many interpolated values. In the bounds, value i + corners is the least
     *                that value i can be in the cell, i + 2 * corners the most
     */
    Shortcuts(final Node.Pool pool, final int corners) {
        this.pool = pool;
        this.corners = corners;
    }

    /** Whether no noise has to be calculated per height. */
    boolean cheap(final Node node) {
        Boolean known = this.cheap.get(node);
        if (known == null) {
            known = this.corners == 0 ? !ColumnMaker.expensive(node) : !node.usesXz && !node.usesY;
            for (final Node input : node.in) {
                known &= this.cheap(input);
            }
            this.cheap.put(node, known);
        }
        return known;
    }

    /** A function that is never below (above) this one. It can be no number, which has to mean that nothing is known. */
    Node bound(final Node node, final boolean up) {
        if (this.cheap(node)) {
            return node;
        }
        final Map<Node, Node> known = up ? this.upper : this.lower;
        Node bound = known.get(node);
        if (bound == null) {
            bound = this.boundNew(node, up);
            // what is known without a look at the position can be better
            if (up ? bound.lo >= node.hi : bound.hi <= node.lo) {
                bound = this.pool.constant(up ? node.hi : node.lo);
            }
            known.put(node, bound);
        }
        return bound;
    }

    private Node boundNew(final Node n, final boolean up) {
        final Node.Pool pool = this.pool;
        final Node fixed = pool.constant(up ? n.hi : n.lo);
        return switch (n.op) {
            case ADD -> pool.add(this.bound(n.in[0], up), this.bound(n.in[1], up));
            case PLUS -> pool.plus(this.bound(n.in[0], up), n.a);
            case TIMES -> pool.times(this.bound(n.in[0], up == n.a >= 0.0), n.a);
            case MIN -> n.a == Double.NEGATIVE_INFINITY || !up ? this.min(this.bound(n.in[0], up), this.bound(n.in[1], up)) : this.bound(n.in[0], true);
            case MAX -> n.a == Double.POSITIVE_INFINITY || up ? this.max(this.bound(n.in[0], up), this.bound(n.in[1], up)) : this.bound(n.in[0], false);
            case HALF, QUARTER, CUBE -> pool.map(n.op, this.bound(n.in[0], up));
            case SQUEEZE -> pool.plus(pool.map(n.op, this.bound(n.in[0], up)), up ? 1.0E-12 : -1.0E-12);
            case ABS -> {
                final Node low = this.bound(n.in[0], false);
                final Node high = this.bound(n.in[0], true);
                yield up ? this.max(pool.map(Node.Op.ABS, low), pool.map(Node.Op.ABS, high))
                    : this.max(pool.constant(0.0), this.max(low, pool.times(high, -1.0)));
            }
            case CLAMP -> n.a <= n.b ? pool.clamp(this.bound(n.in[0], up), n.a, n.b) : fixed;
            case MUL -> {
                final Node a = n.in[0];
                final Node b = n.in[1];
                if (a.lo >= 0.0 && this.cheap(a)) {
                    yield pool.mul(a, this.bound(b, up));
                }
                if (b.lo >= 0.0 && this.cheap(b)) {
                    yield pool.mul(this.bound(a, up), b);
                }
                yield fixed;
            }
            case RANGE -> {
                final Node low = this.bound(n.in[0], false);
                final Node high = this.bound(n.in[0], true);
                final Node inside = this.bound(n.in[1], up);
                final Node outside = this.bound(n.in[2], up);
                final double least = Double.NEGATIVE_INFINITY;
                final double most = Double.POSITIVE_INFINITY;
                final Node result = up ? this.max(inside, outside) : this.min(inside, outside);
                Node sure = inside;
                if (n.b != most) {
                    sure = pool.range(high, least, n.b, sure, result);
                }
                if (n.a != least) {
                    sure = pool.range(low, n.a, most, sure, result);
                }
                if (n.b != most) {
                    sure = pool.range(low, n.b, most, outside, sure);
                }
                if (n.a != least) {
                    sure = pool.range(high, least, n.a, outside, sure);
                }
                yield sure;
            }
            case CORNER_VALUE -> this.corners == 0 ? fixed : pool.value(Node.Op.CORNER_VALUE, (int) n.a + (up ? 2 : 1) * this.corners, n);
            default -> fixed;
        };
    }

    private Node min(final Node a, final Node b) {
        return a == b ? a : this.pool.min(a, b, Double.NEGATIVE_INFINITY);
    }

    private Node max(final Node a, final Node b) {
        return a == b ? a : this.pool.max(a, b, Double.POSITIVE_INFINITY);
    }

    /** The function, but {@link #UNKNOWN} where it is certainly below 0 and that can be known without its noises. The same one if there is no such way. */
    Node orUnknown(final Node node, final Node instead) {
        final Node bound = this.bound(node, true);
        if (this.cheap(node) || !(bound.lo < 0.0)) {
            return instead;
        }
        return this.pool.range(bound, Double.NEGATIVE_INFINITY, 0.0, this.pool.constant(UNKNOWN), instead);
    }
}
