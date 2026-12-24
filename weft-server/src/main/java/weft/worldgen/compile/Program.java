package weft.worldgen.compile;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the noise step asks of a noise router, with the meaning of the game's markers put in. The same function means different things: at the
 * corners of the cells, for a whole cell, for one block of a cell, and at any place of the world (aquifers, ground level).
 *
 * <p>The game's caches are left out where they cannot be seen in the result. Where the order of calls decides what a cache answers, the router
 * is {@link Unsupported}.</p>
 */
public final class Program {
    final Node.Pool pool;
    // per block
    final Node density;
    final Node barrier;
    final Node veinToggle;
    final Node veinRidged;
    final Node veinGap;
    // any place
    final Node flood;
    final Node spread;
    final Node lava;
    final Node erosion;
    final Node depth;
    final Node ground;
    final Node barrierAt; // for carvers
    /**
     * Temperature, humidity, continents, erosion, weirdness, then the depth, and the two halves of the depth if it is a sum: null for each that depends on
     * the height. Null as a whole if the climate is something else with the caches of a chunk than without.
     */
    final Node[] climate;
    /** Values interpolated between the corners of the cells: what they are at a corner. */
    final List<Node> corners = new ArrayList<>();
    /** Values of flat caches that blocks or places ask for: what they are at the first block of a 4x4 column, y 0. */
    final List<Node> flats = new ArrayList<>();
    private final Map<Asked, Node> done = new java.util.HashMap<>();
    private final Map<Node, Node> cornerValues = new IdentityHashMap<>();
    private final Map<Node, Node> flatValues = new LinkedHashMap<>();

    public Program(
        final Node.Pool pool, final boolean aquifers, final boolean veins, final Node finalDensity, final Node barrier, final Node flood, final Node spread,
        final Node lava, final Node erosion, final Node depth, final Node ground, final Node veinToggle, final Node veinRidged, final Node veinGap,
        @javax.annotation.Nullable final Node[] climate
    ) {
        this.pool = pool;
        this.density = this.inCell(finalDensity, true, true);
        final Node zero = pool.constant(0.0);
        this.barrier = aquifers ? this.inCell(barrier, false, false) : zero;
        this.veinToggle = veins ? this.inCell(veinToggle, false, false) : zero;
        this.veinRidged = veins ? this.inCell(veinRidged, false, false) : zero;
        this.veinGap = veins ? this.inCell(veinGap, false, false) : zero;
        this.flood = aquifers ? this.place(flood) : zero;
        this.spread = aquifers ? this.place(spread) : zero;
        this.lava = aquifers ? this.place(lava) : zero;
        this.erosion = aquifers ? this.place(erosion) : zero;
        this.depth = aquifers ? this.place(depth) : zero;
        this.ground = this.place(ground);
        this.barrierAt = aquifers ? this.place(barrier) : zero;
        this.climate = climate == null || !plain(climate) ? null : this.columns(climate);
    }

    /** Without old chunks around, only flat caches answer something else than their function, if that looks at the height: they ask at height 0. */
    private static boolean plain(final Node[] climate) {
        for (final Node node : below(List.of(climate))) {
            if (node.op == Node.Op.FLAT && node.in[0].usesY) {
                return false;
            }
        }
        return true;
    }

    private Node[] columns(final Node[] climate) {
        final Node[] columns = java.util.Arrays.copyOf(climate, climate.length + 2);
        final Node depth = climate[climate.length - 1];
        if (depth.op == Node.Op.ADD) {
            columns[climate.length] = depth.in[0];
            columns[climate.length + 1] = depth.in[1];
        }
        for (int i = 0; i < columns.length; ++i) {
            final Node column = columns[i] == null ? null : this.passed(columns[i]);
            columns[i] = column == null || column.isConst() || column.usesY ? null : column;
        }
        return columns;
    }

    /**
     * The function at the corners of the cells. {@code array}: asked for a whole column at once; asked for single values, some markers would
     * answer with what is left from the last cell.
     */
    private Node atCorner(final Node node, final boolean array) {
        final Node known = this.done.get(new Asked(node, array, false, false));
        if (known != null) {
            return known;
        }
        final Node result = this.atCornerNew(node, array);
        this.done.put(new Asked(node, array, false, false), result);
        return result;
    }

    private Node atCornerNew(final Node node, final boolean array) {
        return switch (node.op) {
            case CORNERS -> {
                if (!array) {
                    throw new Unsupported("an interpolated function inside of another one");
                }
                yield this.atCorner(node.in[0], true);
            }
            case CELL -> throw new Unsupported("a cell cache inside of an interpolated function");
            case ONCE -> this.atCorner(node.in[0], array);
            case SINGLE -> this.atCorner(node.in[0], false);
            case FLAT -> this.flat(node.in[0]);
            default -> this.inputs(node, array, this::atCorner);
        };
    }

    /** The function inside of a cell, {@code whole}: for all blocks at once, else for one block. */
    private Node inCell(final Node node, final boolean array, final boolean whole) {
        final Node known = this.done.get(new Asked(node, array, whole, true));
        if (known != null) {
            return known;
        }
        final Node result = this.inCellNew(node, array, whole);
        this.done.put(new Asked(node, array, whole, true), result);
        return result;
    }

    private Node inCellNew(final Node node, final boolean array, final boolean whole) {
        return switch (node.op) {
            case CORNERS -> {
                Node value = this.cornerValues.get(node);
                if (value == null) {
                    final Node at = this.atCorner(node.in[0], true);
                    if (at.isConst()) {
                        value = at;
                    } else {
                        this.corners.add(at);
                        value = this.pool.value(Node.Op.CORNER_VALUE, this.corners.size() - 1, at);
                    }
                    this.cornerValues.put(node, value);
                }
                yield value;
            }
            case CELL -> {
                if (!whole) {
                    throw new Unsupported("a cell cache asked for single blocks");
                }
                yield this.inCell(node.in[0], true, true);
            }
            case ONCE -> {
                if (whole && !array) {
                    throw new Unsupported("a cache for one value asked for the blocks of a cell");
                }
                yield this.inCell(node.in[0], array, whole);
            }
            case SINGLE -> this.inCell(node.in[0], false, whole);
            case FLAT -> this.flatValues.computeIfAbsent(this.flat(node.in[0]), value -> {
                if (value.isConst()) {
                    return value;
                }
                this.flats.add(value);
                return this.pool.value(Node.Op.FLAT_VALUE, this.flats.size() - 1, value);
            });
            default -> this.inputs(node, array, (input, mode) -> this.inCell(input, mode, whole));
        };
    }

    /** What a flat cache holds: the function at y 0. All other markers pass on such a question. */
    private Node flat(final Node node) {
        return this.pool.replace(this.passed(node), n -> n.op == Node.Op.Y ? this.pool.constant(0.0) : n);
    }

    /** The function at any place. Flat caches stay, their content asks for the position of kind 1. */
    private Node place(final Node node) {
        return this.pool.replace(node, n -> switch (n.op) {
            case CORNERS, CELL, ONCE, SINGLE -> this.place(n.in[0]);
            case FLAT -> {
                final Node inside = this.pool.replace(this.passed(n.in[0]), p -> switch (p.op) {
                    case X -> this.pool.x(1);
                    case Y -> this.pool.y(1);
                    case Z -> this.pool.z(1);
                    default -> p;
                });
                yield inside.isConst() ? inside : this.pool.flatPlace(inside, this.flat(n.in[0]));
            }
            default -> n;
        });
    }

    private Node passed(final Node node) {
        return this.pool.replace(node, n -> switch (n.op) {
            case CORNERS, CELL, ONCE, SINGLE, FLAT -> this.passed(n.in[0]);
            default -> n;
        });
    }

    private record Asked(Node node, boolean array, boolean whole, boolean inside) {
    }

    private interface Mode {
        Node apply(Node input, boolean array);
    }

    private Node inputs(final Node node, final boolean array, final Mode mode) {
        if (node.in.length == 0) {
            return node;
        }
        final Node[] in = new Node[node.in.length];
        for (int i = 0; i < in.length; ++i) {
            in[i] = mode.apply(node.in[i], array);
        }
        return this.pool.with(node, in);
    }

    /** All nodes below these, inputs first. */
    static List<Node> below(final List<Node> roots) {
        final Map<Node, Boolean> seen = new IdentityHashMap<>();
        final List<Node> order = new ArrayList<>();
        for (final Node root : roots) {
            collect(root, seen, order);
        }
        return order;
    }

    private static void collect(final Node node, final Map<Node, Boolean> seen, final List<Node> order) {
        if (seen.put(node, true) == null) {
            for (final Node input : node.in) {
                collect(input, seen, order);
            }
            order.add(node);
        }
    }
}
