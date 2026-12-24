package weft.worldgen.compile;

import java.util.ArrayList;
import java.util.List;

/**
 * What the corners of a cell say about all of its blocks. A value interpolated between the corners lies between the lowest and the highest of
 * them, so a statement like "the density is above 0 in the whole cell" becomes one about corners. A proof that does not succeed says nothing.
 */
final class Proof {
    /** Corners above (or not below) a limit; one bit per corner. */
    record Limit(int corner, double limit, boolean orEqual) {
        /** @return bit i for the value at {@code from + i} */
        long bits(final double[] values, final int from, final int count) {
            long bits = 0L;
            final double limit = this.limit;
            if (this.orEqual) {
                for (int i = 0; i < count; ++i) {
                    bits |= values[from + i] >= limit ? 1L << i : 0L;
                }
            } else {
                for (int i = 0; i < count; ++i) {
                    bits |= values[from + i] > limit ? 1L << i : 0L;
                }
            }
            return bits;
        }
    }

    /** A statement about whole cells. */
    sealed interface Says {
    }

    record Fixed(boolean value) implements Says {
    }

    /** All corners are above the limit, or none is. */
    record Corners(int limit, boolean all) implements Says {
    }

    /** Rows of cells in which it is true. */
    record Rows(boolean[] rows) implements Says {
        @Override
        public boolean equals(final Object other) {
            return other instanceof Rows same && java.util.Arrays.equals(same.rows, this.rows);
        }

        @Override
        public int hashCode() {
            return java.util.Arrays.hashCode(this.rows);
        }
    }

    record Not(Says a) implements Says {
    }

    /** Found out while a chunk is made: 0 the cell has no density and one level of fluid, 1 no structure is near. */
    record Given(int number) implements Says {
    }

    record Both(Says a, Says b) implements Says {
    }

    record Either(Says a, Says b) implements Says {
    }

    static final Says NO = new Fixed(false);
    static final Says YES = new Fixed(true);

    private enum Is { ABOVE, NOT_BELOW, NOT_ABOVE, BELOW }

    final List<Limit> limits = new ArrayList<>();
    private final Program program;
    private final Grid grid;

    Proof(final Program program, final Grid grid) {
        this.program = program;
        this.grid = grid;
    }

    static Says both(final Says a, final Says b) {
        return a == NO || b == NO ? NO : a == YES || a.equals(b) ? b : b == YES ? a : new Both(a, b);
    }

    /** The statement is not sure to be true, not: its contrary is. */
    static Says not(final Says a) {
        return a == YES ? NO : a == NO ? YES : a instanceof Not not ? not.a() : new Not(a);
    }

    static Says either(final Says a, final Says b) {
        return a == YES || b == YES ? YES : a == NO || a.equals(b) ? b : b == NO ? a : new Either(a, b);
    }

    Says above(final Node node, final double limit) {
        return this.always(node, Is.ABOVE, limit);
    }

    Says notAbove(final Node node, final double limit) {
        return this.always(node, Is.NOT_ABOVE, limit);
    }

    Says below(final Node node, final double limit) {
        return this.always(node, Is.BELOW, limit);
    }

    Says notBelow(final Node node, final double limit) {
        return this.always(node, Is.NOT_BELOW, limit);
    }

    private static boolean holds(final double value, final Is is, final double limit) {
        return switch (is) {
            case ABOVE -> value > limit;
            case NOT_BELOW -> value >= limit;
            case NOT_ABOVE -> value <= limit;
            case BELOW -> value < limit;
        };
    }

    private static boolean up(final Is is) {
        return is == Is.ABOVE || is == Is.NOT_BELOW;
    }

    private static Is turned(final Is is) {
        return switch (is) {
            case ABOVE -> Is.BELOW;
            case BELOW -> Is.ABOVE;
            case NOT_BELOW -> Is.NOT_ABOVE;
            case NOT_ABOVE -> Is.NOT_BELOW;
        };
    }

    private record Asked(Node node, Is is, double limit) {
    }

    private final java.util.Map<Asked, Says> known = new java.util.HashMap<>();

    private Says always(final Node n, final Is is, final double limit) {
        final Asked asked = new Asked(n, is, limit);
        Says says = this.known.get(asked);
        if (says == null) {
            says = this.alwaysNew(n, is, limit);
            this.known.put(asked, says);
        }
        return says;
    }

    private Says alwaysNew(final Node n, final Is is, final double limit) {
        if (n.lo == n.lo && holds(up(is) ? n.lo : n.hi, is, limit)) {
            return YES;
        }
        if (!n.usesXz && n.usesY) {
            return this.rows(n, is, limit);
        }
        return switch (n.op) {
            case CORNER_VALUE -> this.corners(n, is, limit);
            // x + a is rounded, so the comparison is exact against 0 only; else with a distance
            case PLUS -> limit == 0.0 ? this.always(n.in[0], is, -n.a) : this.apart(n.in[0], is, limit - n.a, Math.abs(limit) + Math.abs(n.a));
            case TIMES -> {
                if (n.a == 0.0) {
                    yield NO;
                }
                final Is inner = n.a > 0.0 ? is : turned(is);
                if (limit == 0.0) {
                    // a product of two numbers that are not tiny is not rounded to 0
                    yield is == Is.ABOVE || is == Is.BELOW ? this.notTiny(n.in[0], inner) : this.always(n.in[0], inner, 0.0);
                }
                yield this.apart(n.in[0], inner, limit / n.a, Math.abs(limit / n.a));
            }
            case HALF, QUARTER, CUBE, SQUEEZE -> limit != 0.0 ? NO
                : is == Is.ABOVE || is == Is.BELOW ? this.notTiny(n.in[0], is) : this.always(n.in[0], is, 0.0);
            case ABS -> switch (is) {
                case BELOW, NOT_ABOVE -> both(this.always(n.in[0], is, limit), this.always(n.in[0], turned(is), -limit));
                default -> either(this.always(n.in[0], is, limit), this.always(n.in[0], turned(is), -limit));
            };
            case ADD -> limit != 0.0 ? NO : both(this.always(n.in[0], is, 0.0), this.always(n.in[1], up(is) ? Is.NOT_BELOW : Is.NOT_ABOVE, 0.0));
            case MIN -> up(is) ? both(this.always(n.in[0], is, limit), this.always(n.in[1], is, limit))
                : n.a != Double.NEGATIVE_INFINITY ? this.always(n.in[0], is, limit)
                : either(this.always(n.in[0], is, limit), this.always(n.in[1], is, limit));
            case MAX -> !up(is) ? both(this.always(n.in[0], is, limit), this.always(n.in[1], is, limit))
                : n.a != Double.POSITIVE_INFINITY ? this.always(n.in[0], is, limit)
                : either(this.always(n.in[0], is, limit), this.always(n.in[1], is, limit));
            case CLAMP -> {
                if (!(n.a <= n.b)) {
                    yield NO;
                }
                yield holds(up(is) ? n.b : n.a, is, limit) ? this.always(n.in[0], is, limit) : NO;
            }
            case RANGE -> {
                final Says inside = this.always(n.in[1], is, limit);
                final Says outside = this.always(n.in[2], is, limit);
                final Says bothSides = both(inside, outside);
                yield bothSides == YES ? YES
                    : either(either(both(this.inside(n), inside), both(this.outside(n), outside)), bothSides);
            }
            default -> NO;
        };
    }

    /** The input of a range choice is in the range everywhere. */
    Says inside(final Node range) {
        return both(
            range.a == Double.NEGATIVE_INFINITY ? YES : this.always(range.in[0], Is.NOT_BELOW, range.a),
            range.b == Double.POSITIVE_INFINITY ? YES : this.always(range.in[0], Is.BELOW, range.b)
        );
    }

    Says outside(final Node range) {
        return either(
            range.a == Double.NEGATIVE_INFINITY ? NO : this.always(range.in[0], Is.BELOW, range.a),
            range.b == Double.POSITIVE_INFINITY ? NO : this.always(range.in[0], Is.NOT_BELOW, range.b)
        );
    }

    /** With a distance that is much more than rounding can make. */
    private Says apart(final Node n, final Is is, final double limit, final double size) {
        final double distance = size * 1.0E-12;
        return this.always(n, is, up(is) ? limit + distance : limit - distance);
    }

    /** Above (below) 0 by so much that a factor or a third power cannot make it 0. */
    private Says notTiny(final Node n, final Is is) {
        final double least = least(n);
        return least > 1.0E-90 ? this.always(n, is, 0.0) : this.always(n, is, up(is) ? 1.0E-90 : -1.0E-90);
    }

    /** What is not 0 is at least this far from 0. */
    private double least(final Node n) {
        return switch (n.op) {
            // between corners: at least a 16th in each direction of the smallest corner, if they are all on one side
            case CORNER_VALUE -> least(this.program.corners.get((int) n.a)) / 8192.0;
            case PLUS -> Math.abs(n.a) * 0x1p-55;
            case TIMES -> least(n.in[0]) * Math.abs(n.a) / 2.0;
            case HALF, QUARTER -> least(n.in[0]) / 8.0;
            case MIN, MAX, ADD -> n.op == Node.Op.ADD ? 0.0 : Math.min(least(n.in[0]), least(n.in[1]));
            case CONST -> n.a == 0.0 ? 1.0 : Math.abs(n.a);
            default -> 0.0;
        };
    }

    private Says corners(final Node n, final Is is, final double limit) {
        double at = limit;
        final double size = Math.max(Math.abs(limit), Math.max(Math.abs(n.lo), Math.abs(n.hi)));
        if (size == Double.POSITIVE_INFINITY) {
            return NO; // could be no number, which is on no side
        }
        if (limit != 0.0) {
            // interpolation rounds: only against 0 it cannot leave the side on which the corners are
            at = up(is) ? limit + size * 1.0E-12 : limit - size * 1.0E-12;
        }
        final Limit wanted = new Limit((int) n.a, at, is == Is.NOT_BELOW || is == Is.BELOW);
        int number = this.limits.indexOf(wanted);
        if (number < 0) {
            number = this.limits.size();
            this.limits.add(wanted);
        }
        return new Corners(number, up(is));
    }

    /** Only the height decides. */
    private Says rows(final Node n, final Is is, final double limit) {
        final boolean[] rows = new boolean[this.grid.cellsY()];
        boolean any = false;
        boolean all = true;
        for (int row = 0; row < rows.length; ++row) {
            boolean good = true;
            for (int i = 0; i < this.grid.cellHeight(); ++i) {
                final int y = this.grid.minY() + row * this.grid.cellHeight() + i;
                good &= holds(Eval.at(n, 0, y, 0, 0, y, 0), is, limit);
            }
            rows[row] = good;
            any |= good;
            all &= good;
        }
        return all ? YES : any ? new Rows(rows) : NO;
    }

    /** What is left of the statement when only these interpolated values are known. */
    Says restrict(final Says says, final java.util.Set<Integer> corners, final boolean given) {
        return switch (says) {
            case Corners c -> corners.contains(this.limits.get(c.limit()).corner()) ? c : NO;
            case Given g -> given ? g : NO;
            case Not n -> not(this.restrict(n.a(), corners, given));
            case Both b -> both(this.restrict(b.a(), corners, given), this.restrict(b.b(), corners, given));
            case Either e -> either(this.restrict(e.a(), corners, given), this.restrict(e.b(), corners, given));
            default -> says;
        };
    }

    /** Which interpolated values a statement needs. */
    void uses(final Says says, final java.util.Set<Integer> corners) {
        switch (says) {
            case Corners c -> corners.add(this.limits.get(c.limit()).corner());
            case Not n -> this.uses(n.a(), corners);
            case Both b -> {
                this.uses(b.a(), corners);
                this.uses(b.b(), corners);
            }
            case Either e -> {
                this.uses(e.a(), corners);
                this.uses(e.b(), corners);
            }
            default -> {
            }
        }
    }
}
