package weft.worldgen.compile;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * One operation of a noise router. Nodes with the same operation, constants and inputs are the same object ({@link Pool}), so a part that a
 * router uses in several places is one node here, whatever a data pack wrote.
 *
 * <p>Every node does exactly what the density function of the game does, operation by operation, with its limits: {@code lo} and {@code hi} are
 * bounds that really hold (the game's own minValue and maxValue do not always).</p>
 */
public final class Node {
    public enum Op {
        CONST, X, Y, Z, GRADIENT, NOISE, BLENDED, ISLANDS, SPLINE, OPAQUE, WEIRD,
        TIMES, PLUS, ADD, MUL, MIN, MAX, ABS, SQUARE, CUBE, HALF, QUARTER, SQUEEZE, CLAMP, RANGE,
        // the markers of the game: what they mean depends on who asks
        FLAT, CORNERS, CELL, ONCE,
        // the game asks this input value by value, even if somebody wants a whole array
        SINGLE,
        // a marker that has got its meaning: value number (int) a, of the corners, of the flat table
        CORNER_VALUE, FLAT_VALUE
    }

    /** Position nodes: a = 0 the position asked for, 1 the position of a flat cache (4x4 columns, y 0 inside of the chunk). */
    final Op op;
    final Node[] in;
    final double a;
    final double b;
    final double c;
    final double d;
    final Object ref;
    final int id;
    final double lo;
    final double hi;
    final boolean usesXz;
    public final boolean usesY;
    public final boolean marked; // has a marker below whose answer depends on how it is asked

    private Node(final int id, final Op op, final Node[] in, final double a, final double b, final double c, final double d, final Object ref) {
        this.id = id;
        this.op = op;
        this.in = in;
        this.a = a;
        this.b = b;
        this.c = c;
        this.d = d;
        this.ref = ref;
        boolean xz = op == Op.X || op == Op.Z || op == Op.CORNER_VALUE || op == Op.FLAT_VALUE
            || op == Op.FLAT && ref != null; // inside of the chunk something else than outside
        boolean y = op == Op.Y || op == Op.CORNER_VALUE;
        boolean marked = op == Op.CORNERS || op == Op.CELL || op == Op.ONCE;
        for (final Node node : in) {
            xz |= node.usesXz;
            y |= node.usesY;
            marked |= node.marked;
        }
        this.usesXz = xz;
        this.usesY = y;
        this.marked = marked && op != Op.FLAT;
        final double[] limits = Limits.of(this);
        this.lo = limits[0];
        this.hi = limits[1];
    }

    boolean isConst() {
        return this.op == Op.CONST;
    }

    @Override
    public String toString() {
        return "#" + this.id + " " + this.op;
    }

    private record Key(Op op, List<Node> in, long a, long b, long c, long d, Object ref) {
        @Override
        public boolean equals(final Object other) {
            return other instanceof Key key && key.op == this.op && key.a == this.a && key.b == this.b && key.c == this.c && key.d == this.d
                && key.ref == this.ref && key.in.equals(this.in);
        }

        @Override
        public int hashCode() {
            return ((((this.op.ordinal() * 31 + Long.hashCode(this.a)) * 31 + Long.hashCode(this.b)) * 31 + Long.hashCode(this.c)) * 31
                + System.identityHashCode(this.ref)) * 31 + this.in.hashCode();
        }
    }

    /** Makes nodes. Does what can be calculated or decided beforehand, only where the result has the same bits. */
    public static final class Pool {
        private final Map<Key, Node> nodes = new HashMap<>();
        final List<Node> all = new ArrayList<>();

        private Node make(final Op op, final double a, final double b, final double c, final double d, final Object ref, final Node... in) {
            final Key key = new Key(op, List.of(in), Double.doubleToRawLongBits(a), Double.doubleToRawLongBits(b), Double.doubleToRawLongBits(c),
                Double.doubleToRawLongBits(d), ref);
            Node node = this.nodes.get(key);
            if (node == null) {
                node = new Node(this.all.size(), op, in.clone(), a, b, c, d, ref);
                this.nodes.put(key, node);
                this.all.add(node);
            }
            return node;
        }

        public Node constant(final double value) {
            return this.make(Op.CONST, value, 0, 0, 0, null);
        }

        public Node x(final int kind) {
            return this.make(Op.X, kind, 0, 0, 0, null);
        }

        public Node y(final int kind) {
            return this.make(Op.Y, kind, 0, 0, 0, null);
        }

        public Node z(final int kind) {
            return this.make(Op.Z, kind, 0, 0, 0, null);
        }

        /** Even an interpolated constant is something else than the constant: before the first cell the game answers 0. {@link Program} looks at that. */
        public Node marker(final Op op, final Node of) {
            return of.isConst() && (op == Op.FLAT || op == Op.ONCE) ? of : this.make(op, 0, 0, 0, 0, null, of);
        }

        /** Only kept where it makes a difference, which is above markers. */
        public Node single(final Node of) {
            return of.marked ? this.make(Op.SINGLE, 0, 0, 0, 0, null, of) : of;
        }

        /** A flat cache asked at any place: {@code inside} is the function at the position of kind 1, {@code flat} what the cache holds. */
        Node flatPlace(final Node inside, final Node flat) {
            return this.make(Op.FLAT, 1, 0, 0, 0, flat, inside);
        }

        Node value(final Op op, final int number, final Node from) {
            return this.make(op, number, from.lo, from.hi, 0, null);
        }

        public Node gradient(final Node y, final int fromY, final int toY, final double from, final double to) {
            return y.isConst() ? this.constant(Eval.gradient((int) y.a, fromY, toY, from, to)) : this.make(Op.GRADIENT, fromY, toY, from, to, null, y);
        }

        public Node noise(final NoiseData noise, final Node x, final Node y, final Node z) {
            return this.make(Op.NOISE, 0, 0, 0, 0, noise, noZero(x), noZero(y), noZero(z));
        }

        /** y * 0.0, as noises with y scale 0 have it: 0 or -0, which makes no difference to a noise. */
        private Node noZero(final Node node) {
            return node.op == Op.TIMES && node.a == 0.0 && node.in[0].op == Op.Y ? this.constant(0.0)
                : node.op == Op.PLUS && node.a == 0.0 ? this.noZero(node.in[0]) : node;
        }

        public Node blended(final BlendedData noise, final Node x, final Node y, final Node z) {
            return this.make(Op.BLENDED, 0, 0, 0, 0, noise, x, y, z);
        }

        public Node islands(final Object noise, final Node x, final Node z) {
            return this.make(Op.ISLANDS, 0, 0, 0, 0, noise, x, z);
        }

        public Node opaque(final Object function, final Node x, final Node y, final Node z) {
            return this.make(Op.OPAQUE, 0, 0, 0, 0, function, x, y, z);
        }

        public Node spline(final SplineData spline, final Node... coordinates) {
            return this.make(Op.SPLINE, 0, 0, 0, 0, spline, coordinates);
        }

        /** a = 3 or 2: which table of rarities. */
        public Node weird(final int table, final NoiseData noise, final Node rarity, final Node x, final Node y, final Node z) {
            return this.make(Op.WEIRD, table, 0, 0, 0, noise, rarity, x, y, z);
        }

        public Node times(final Node of, final double by) {
            return of.isConst() ? this.constant(of.a * by) : this.make(Op.TIMES, by, 0, 0, 0, null, of);
        }

        public Node plus(final Node of, final double what) {
            return of.isConst() ? this.constant(of.a + what) : this.make(Op.PLUS, what, 0, 0, 0, null, of);
        }

        public Node add(final Node a, final Node b) {
            return a.isConst() && b.isConst() ? this.constant(a.a + b.a) : a.isConst() ? this.plus(b, a.a) : b.isConst() ? this.plus(a, b.a)
                : this.make(Op.ADD, 0, 0, 0, 0, null, a, b);
        }

        /** 0 if the first is 0, without a look at the second. */
        public Node mul(final Node a, final Node b) {
            if (a.isConst()) {
                return a.a == 0.0 ? this.constant(0.0) : this.times(b, a.a);
            }
            return this.make(Op.MUL, 0, 0, 0, 0, null, a, b);
        }

        /**
         * The first if it is below the limit, else the smaller one. The limit is what the game thinks the second cannot be below. In the node, a is
         * the limit that has to be tested, b one that may be tested to leave out the second, c the game's.
         */
        public Node min(final Node a, final Node b, final double limit) {
            if (a.hi < limit) {
                return a;
            }
            // a true limit changes nothing, and then the test is not needed either
            final double test = a.lo >= limit || b.lo >= limit ? Double.NEGATIVE_INFINITY : limit;
            if (test == Double.NEGATIVE_INFINITY) {
                if (a.isConst() && b.isConst()) {
                    return this.constant(Math.min(a.a, b.a));
                }
                if (a.hi < b.lo) {
                    return a;
                }
                if (b.hi < a.lo) {
                    return b;
                }
            }
            return this.make(Op.MIN, test, b.lo >= limit ? limit : Double.NEGATIVE_INFINITY, limit, 0, null, a, b);
        }

        public Node max(final Node a, final Node b, final double limit) {
            if (a.lo > limit) {
                return a;
            }
            final double test = a.hi <= limit || b.hi <= limit ? Double.POSITIVE_INFINITY : limit;
            if (test == Double.POSITIVE_INFINITY) {
                if (a.isConst() && b.isConst()) {
                    return this.constant(Math.max(a.a, b.a));
                }
                if (a.lo > b.hi) {
                    return a;
                }
                if (b.lo > a.hi) {
                    return b;
                }
            }
            return this.make(Op.MAX, test, b.hi <= limit ? limit : Double.POSITIVE_INFINITY, limit, 0, null, a, b);
        }

        public Node map(final Op op, final Node of) {
            return of.isConst() ? this.constant(Eval.map(op, of.a)) : this.make(op, 0, 0, 0, 0, null, of);
        }

        public Node clamp(final Node of, final double min, final double max) {
            return of.isConst() ? this.constant(of.a < min ? min : Math.min(of.a, max)) : of.lo >= min && of.hi <= max ? of : this.make(Op.CLAMP, min, max, 0, 0, null, of);
        }

        public Node range(final Node of, final double min, final double max, final Node inside, final Node outside) {
            if (inside == outside || of.lo >= min && of.hi < max) {
                return inside;
            }
            if (of.hi < min || of.lo >= max) {
                return outside;
            }
            return this.make(Op.RANGE, of.lo >= min ? Double.NEGATIVE_INFINITY : min, of.hi < max ? Double.POSITIVE_INFINITY : max, 0, 0, null, of, inside, outside);
        }

        /** The same node with other inputs. */
        Node with(final Node node, final Node... in) {
            return switch (node.op) {
                case CONST, X, Y, Z, CORNER_VALUE, FLAT_VALUE -> node;
                case GRADIENT -> this.gradient(in[0], (int) node.a, (int) node.b, node.c, node.d);
                case NOISE -> this.noise((NoiseData) node.ref, in[0], in[1], in[2]);
                case BLENDED -> this.blended((BlendedData) node.ref, in[0], in[1], in[2]);
                case ISLANDS -> this.islands(node.ref, in[0], in[1]);
                case OPAQUE -> this.opaque(node.ref, in[0], in[1], in[2]);
                case SPLINE -> this.spline((SplineData) node.ref, in);
                case WEIRD -> this.weird((int) node.a, (NoiseData) node.ref, in[0], in[1], in[2], in[3]);
                case TIMES -> this.times(in[0], node.a);
                case PLUS -> this.plus(in[0], node.a);
                case ADD -> this.add(in[0], in[1]);
                case MUL -> this.mul(in[0], in[1]);
                case MIN -> this.min(in[0], in[1], node.c);
                case MAX -> this.max(in[0], in[1], node.c);
                case ABS, SQUARE, CUBE, HALF, QUARTER, SQUEEZE -> this.map(node.op, in[0]);
                case CLAMP -> this.clamp(in[0], node.a, node.b);
                case RANGE -> this.range(in[0], node.a, node.b, in[1], in[2]);
                case SINGLE -> this.single(in[0]);
                case FLAT, CORNERS, CELL, ONCE -> node.ref != null ? this.flatPlace(in[0], (Node) node.ref) : this.marker(node.op, in[0]);
            };
        }

        /** Replaces nodes from the top: what {@code change} returns as another node is taken as it is, for the rest the inputs are done. */
        Node replace(final Node node, final UnaryOperator<Node> change) {
            return this.replace(node, change, new IdentityHashMap<>());
        }

        private Node replace(final Node node, final UnaryOperator<Node> change, final Map<Node, Node> done) {
            Node result = done.get(node);
            if (result == null) {
                result = change.apply(node);
                if (result == node && node.in.length > 0) {
                    final Node[] in = new Node[node.in.length];
                    boolean same = true;
                    for (int i = 0; i < in.length; ++i) {
                        in[i] = this.replace(node.in[i], change, done);
                        same &= in[i] == node.in[i];
                    }
                    if (!same) {
                        result = this.with(node, in);
                    }
                }
                done.put(node, result);
            }
            return result;
        }
    }
}
