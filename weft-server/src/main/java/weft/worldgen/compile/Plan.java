package weft.worldgen.compile;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.level.levelgen.OreVeinifier;

/** In which order the interpolated values of a chunk are calculated, and in which cells each of them can matter. */
final class Plan {
    /** Values that are calculated together, at the corners of the cells for which the statement is true. */
    record Stage(List<Integer> corners, Proof.Says needed) {
    }

    /** A choice inside of the density that is often decided for a whole cell. */
    record Choice(Node range, Proof.Says inside, Proof.Says outside) {
    }

    static final Proof.Says EVEN = new Proof.Given(0);
    static final Proof.Says FREE = new Proof.Given(1);

    final Proof proof;
    final List<Stage> stages = new ArrayList<>();
    /** No block of the cell is empty (without structures). */
    final Proof.Says solid;
    /** No block of the cell is solid (without structures). */
    final Proof.Says open;
    /** The cell can have ore veins. */
    final Proof.Says veins;
    final List<Choice> choices = new ArrayList<>();

    Plan(final Program program, final Grid grid, final boolean hasVeins) {
        this.proof = new Proof(program, grid);
        this.solid = this.proof.above(program.density, 0.0);
        this.open = this.proof.notAbove(program.density, 0.0);

        final Proof.Says some = Proof.not(EVEN);
        final Map<Node, Proof.Says> demand = new IdentityHashMap<>();
        this.demand(program.density, some, demand);
        if (hasVeins) {
            final double least = 0.4F;
            final Proof.Says none = Proof.both(this.proof.below(program.veinToggle, least), this.proof.notBelow(program.veinToggle, -least));
            final Proof.Says rows = Proof.both(Proof.not(EVEN), rows(grid));
            final Proof.Says rich = Proof.both(rows, Proof.not(none));
            this.demand(program.veinToggle, rows, demand);
            this.demand(program.veinRidged, rich, demand);
            this.demand(program.veinGap, rich, demand);
            this.veins = Proof.both(rich, Proof.not(this.proof.notBelow(program.veinRidged, 0.0)));
        } else {
            this.veins = Proof.NO;
        }
        this.demand(program.barrier, some, demand);

        final List<Integer> left = new ArrayList<>();
        final Proof.Says[] needed = new Proof.Says[program.corners.size()];
        for (int i = 0; i < needed.length; ++i) {
            needed[i] = Proof.NO;
            left.add(i);
        }
        for (final Map.Entry<Node, Proof.Says> entry : demand.entrySet()) {
            if (entry.getKey().op == Node.Op.CORNER_VALUE) {
                needed[(int) entry.getKey().a] = entry.getValue();
            }
        }
        // first the values that alone can say that a cell is open
        final Set<Integer> known = new HashSet<>();
        final List<Integer> first = new ArrayList<>();
        for (final int i : left) {
            if (this.proof.restrict(this.open, Set.of(i), false) != Proof.NO) {
                first.add(i);
            }
        }
        if (first.isEmpty() || first.size() == left.size()) {
            if (!left.isEmpty()) {
                this.stages.add(new Stage(List.copyOf(left), Proof.YES));
            }
            left.clear();
        } else {
            this.stages.add(new Stage(List.copyOf(first), Proof.YES));
            left.removeAll(first);
            known.addAll(first);
        }
        while (!left.isEmpty()) {
            final List<Integer> next = new ArrayList<>();
            for (final int i : left) {
                final Set<Integer> uses = new HashSet<>();
                this.proof.uses(needed[i], uses);
                uses.remove(i);
                if (known.containsAll(uses)) {
                    next.add(i);
                }
            }
            if (next.isEmpty()) {
                next.add(left.getFirst());
            }
            final Map<Proof.Says, List<Integer>> groups = new java.util.LinkedHashMap<>();
            for (final int i : next) {
                groups.computeIfAbsent(this.proof.restrict(needed[i], known, true), key -> new ArrayList<>()).add(i);
            }
            groups.forEach((says, corners) -> this.stages.add(new Stage(corners, says)));
            left.removeAll(next);
            known.addAll(next);
        }

        for (final Node node : Program.below(List.of(program.density))) {
            if (node.op == Node.Op.RANGE && this.choices.size() < 2) {
                final Proof.Says inside = this.proof.inside(node);
                final Proof.Says outside = this.proof.outside(node);
                if (inside != Proof.NO || outside != Proof.NO) {
                    this.choices.add(new Choice(node, inside, outside));
                }
            }
        }
        this.guess(program);
    }

    /** Values of the first stage that are asked for by the density alone, and of which the proofs only want to know whether they are above 0 or more. */
    final Set<Integer> guessed = new HashSet<>();

    private void guess(final Program program) {
        if (this.stages.isEmpty()) {
            return;
        }
        this.guessed.addAll(this.stages.getFirst().corners());
        for (final Node node : Program.below(List.of(program.barrier, program.veinToggle, program.veinRidged, program.veinGap))) {
            if (node.op == Node.Op.CORNER_VALUE) {
                this.guessed.remove((int) node.a);
            }
        }
        for (final Proof.Limit limit : this.proof.limits) {
            if (limit.limit() < 0.0) {
                this.guessed.remove(limit.corner());
            }
        }
    }

    private static Proof.Says rows(final Grid grid) {
        final boolean[] rows = new boolean[grid.cellsY()];
        for (int row = 0; row < rows.length; ++row) {
            final int low = grid.cornerHeight(row);
            final int high = low + grid.cellHeight() - 1;
            rows[row] = high >= OreVeinifier.weft$minY(false) && low <= OreVeinifier.weft$maxY(false)
                || high >= OreVeinifier.weft$minY(true) && low <= OreVeinifier.weft$maxY(true);
        }
        return new Proof.Rows(rows);
    }

    /** Adds in which cells each node below this one can matter. */
    private void demand(final Node root, final Proof.Says says, final Map<Node, Proof.Says> all) {
        final Map<Node, Proof.Says> mine = new IdentityHashMap<>();
        mine.put(root, says);
        final List<Node> order = Program.below(List.of(root));
        for (int i = order.size() - 1; i >= 0; --i) {
            final Node node = order.get(i);
            final Proof.Says here = mine.get(node);
            for (int j = 0; j < node.in.length; ++j) {
                final Proof.Says more = switch (node.op) {
                    case RANGE -> j == 0 ? here : Proof.both(here, Proof.not(j == 1 ? this.proof.outside(node) : this.proof.inside(node)));
                    default -> here;
                };
                mine.merge(node.in[j], more, (a, b) -> a.equals(b) ? a : Proof.either(a, b));
            }
            all.merge(node, here, (a, b) -> a.equals(b) ? a : Proof.either(a, b));
        }
    }
}
