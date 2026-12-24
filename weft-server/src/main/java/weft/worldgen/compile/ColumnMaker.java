package weft.worldgen.compile;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Writes the code for the corners of the cells in one column. Noises are calculated for all heights at once, and only for those at which the
 * choices of the router lead to them: each value has a mask of the heights at which somebody needs it.
 */
final class ColumnMaker implements Opcodes {
    private static final int TERMS = 16;
    private static final int STEPS = 40; // per method, so that all of them are small enough for the JIT compiler

    /** A comparison that decides which side of a choice is needed. */
    private record Test(Node input, boolean greater, double a, double b) {
        boolean holds(final double value) {
            return this.greater ? value > this.a : value >= this.a && value < this.b;
        }
    }

    private record Literal(Test test, boolean holds) {
        Literal not() {
            return new Literal(this.test, !this.holds);
        }
    }

    /** One of these sets is true. */
    private record Mask(Set<Set<Literal>> terms) {
        static final Mask ALL = new Mask(Set.of(Set.of()));

        Mask and(final Literal literal) {
            final Set<Set<Literal>> result = new HashSet<>();
            for (final Set<Literal> term : this.terms) {
                if (term.contains(literal)) {
                    result.add(term);
                } else if (!term.contains(literal.not())) {
                    final Set<Literal> more = new HashSet<>(term);
                    more.add(literal);
                    result.add(Set.copyOf(more));
                }
            }
            return of(result);
        }

        Mask or(final Mask other) {
            final Set<Set<Literal>> result = new HashSet<>(this.terms);
            result.addAll(other.terms);
            return of(result);
        }

        Mask without(final Set<Test> tests) {
            final Set<Set<Literal>> result = new HashSet<>();
            for (final Set<Literal> term : this.terms) {
                final Set<Literal> less = new HashSet<>(term);
                less.removeIf(literal -> tests.contains(literal.test));
                result.add(Set.copyOf(less));
            }
            return of(result);
        }

        private static Mask of(final Set<Set<Literal>> terms) {
            boolean again = true;
            while (again) {
                again = false;
                // a or (not a and b) is a or b, and what contains another term adds nothing
                search:
                for (final Set<Literal> term : List.copyOf(terms)) {
                    for (final Set<Literal> other : terms) {
                        if (other != term && other.size() <= term.size()) {
                            if (term.containsAll(other)) {
                                terms.remove(term);
                                again = true;
                                break search;
                            }
                            for (final Literal literal : other) {
                                if (term.contains(literal.not())) {
                                    final Set<Literal> rest = new HashSet<>(other);
                                    rest.remove(literal);
                                    if (term.containsAll(rest)) {
                                        final Set<Literal> less = new HashSet<>(term);
                                        less.remove(literal.not());
                                        terms.remove(term);
                                        terms.add(Set.copyOf(less));
                                        again = true;
                                        break search;
                                    }
                                }
                            }
                        }
                    }
                }
            }
            return terms.size() > TERMS ? ALL : new Mask(terms);
        }
    }

    /** What is done for one column, one after the other. */
    private sealed interface Step {
    }

    /** Calculates a node at the heights of a mask. */
    private record Values(Node node, int mask) implements Step {
    }

    /** Finds the heights at which a test holds. */
    private record Bits(Test test, int number, int mask) implements Step {
    }

    /** Makes a mask from tests. */
    private record Combine(int mask, Mask from) implements Step {
    }

    private final Maker maker;
    private final Grid grid;
    private final List<Integer> outputs;
    private final Map<Node, Integer> output = new IdentityHashMap<>(); // the interpolated value for which a node is
    private final Map<Node, Mask> demand = new IdentityHashMap<>();
    /** Nodes with an array of their own. */
    private final Set<Node> stored = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Node, Test> tests = new IdentityHashMap<>(); // of choices that leave something out
    private final List<Step> steps = new ArrayList<>();
    private final Map<Test, Integer> bits = new HashMap<>();
    private final Map<Mask, Integer> masks = new HashMap<>();
    private final Map<Node, Integer> maskOf = new IdentityHashMap<>();
    private final Set<Node> done = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Node> active = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Node, Integer> arrays = new IdentityHashMap<>();

    private final Set<Integer> guessed;
    private final Map<Integer, Node> rootOf = new HashMap<>();

    /** @param guessed the interpolated values that may be {@link Shortcuts#UNKNOWN} */
    ColumnMaker(final Maker maker, final List<Integer> outputs, final Set<Integer> guessed) {
        this.maker = maker;
        this.grid = maker.grid;
        this.outputs = outputs;
        this.guessed = guessed;
    }

    /** Whether it can leave a value {@link Shortcuts#UNKNOWN}. */
    boolean guesses() {
        return this.guessing;
    }

    private boolean guessing;

    private static boolean varies(final Node node) {
        return node.usesXz && node.usesY;
    }

    static boolean expensive(final Node node) {
        return varies(node) && switch (node.op) {
            case NOISE, BLENDED, WEIRD, OPAQUE, SPLINE -> true;
            default -> false;
        };
    }

    private static boolean leadsToExpensive(final Node node) {
        for (final Node below : Program.below(List.of(node))) {
            if (expensive(below)) {
                return true;
            }
        }
        return false;
    }

    /** @return the name of a method (part, c, x, z, row) */
    String make() {
        this.shorten();
        final List<Node> roots = new ArrayList<>();
        for (final int i : this.outputs) {
            final Node node = this.rootOf.get(i);
            if (!roots.contains(node)) {
                roots.add(node);
                this.output.put(node, i);
            }
        }
        this.analyse(roots);
        this.masks.put(Mask.ALL, 0);
        for (final Node root : roots) {
            if (!this.value(root)) {
                throw new IllegalStateException("no order for " + root);
            }
        }
        this.arrays();
        return this.write();
    }

    // ---- what makes no difference

    /** From here on the values of a node are all the same to everybody: the highest that is not, and the lowest. */
    private record Span(double low, double high) {
        static final Span ALL = new Span(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY);

        Span or(final Span other) {
            return new Span(Math.min(this.low, other.low), Math.max(this.high, other.high));
        }

        Span and(final Span other) {
            return new Span(Math.max(this.low, other.low), Math.min(this.high, other.high));
        }

        /** With a distance that is much more than rounding can make. */
        static Span wide(final double low, final double high, final double size) {
            return new Span(low - 1.0E-9 * (Math.abs(low) + size), high + 1.0E-9 * (Math.abs(high) + size));
        }
    }

    /** Puts choices into the functions that leave out noises where their sum is beyond the span. */
    private void shorten() {
        final List<Node> roots = new ArrayList<>();
        for (final int i : this.outputs) {
            if (!roots.contains(this.maker.program.corners.get(i))) {
                roots.add(this.maker.program.corners.get(i));
            }
        }
        this.analyse(roots);
        final Map<Node, Span> spans = new IdentityHashMap<>();
        final Map<Node, Integer> uses = new IdentityHashMap<>();
        final List<Node> order = Program.below(roots);
        for (final Node root : roots) {
            spans.put(root, Span.ALL);
        }
        for (int i = order.size() - 1; i >= 0; --i) {
            final Node node = order.get(i);
            for (int j = 0; j < node.in.length; ++j) {
                uses.merge(node.in[j], 1, Integer::sum);
                spans.merge(node.in[j], this.span(node, j, spans.get(node)), Span::or);
            }
        }
        final Shortcuts shortcuts = new Shortcuts(this.maker.program.pool);
        final Map<Node, Node> shorter = new IdentityHashMap<>();
        for (final Node node : order) {
            final Node[] in = new Node[node.in.length];
            boolean same = true;
            boolean saves = false;
            for (int j = 0; j < in.length; ++j) {
                in[j] = shorter.get(node.in[j]);
                same &= in[j] == node.in[j];
                saves |= expensive(node.in[j]) && uses.get(node.in[j]) == 1;
            }
            Node now = same ? node : this.maker.program.pool.with(node, in);
            final Span span = spans.get(node);
            if (saves && varies(node) && !roots.contains(node) && !shortcuts.cheap(node)) {
                now = this.beyond(shortcuts.bound(node, false), span.high, true, now);
                now = this.beyond(shortcuts.bound(node, true), span.low, false, now);
            }
            shorter.put(node, now);
        }
        for (final int i : this.outputs) {
            final Node node = this.maker.program.corners.get(i);
            final Node exact = shorter.get(node);
            final Node root = this.guessed.contains(i) ? shortcuts.orUnknown(node, exact) : exact;
            this.guessing |= root != exact;
            this.rootOf.put(i, root);
        }
        this.demand.clear();
        this.stored.clear();
        this.tests.clear();
    }

    private Node beyond(final Node bound, final double limit, final boolean above, final Node node) {
        if (Double.isInfinite(limit) || bound.isConst()) {
            return node;
        }
        final Node.Pool pool = this.maker.program.pool;
        final double far = Math.abs(limit) + 1.0;
        return above ? pool.range(bound, limit, Double.POSITIVE_INFINITY, pool.constant(limit + far), node)
            : pool.range(bound, Double.NEGATIVE_INFINITY, limit, pool.constant(limit - far), node);
    }

    /** Which values of input j make a difference for the node, if of its own those in the span do. */
    private Span span(final Node node, final int j, final Span own) {
        final Node input = node.in[j];
        final Node other = node.in.length == 2 ? node.in[1 - j] : null;
        final double inf = Double.POSITIVE_INFINITY;
        final Span here = switch (node.op) {
            case PLUS -> Span.wide(own.low - node.a, own.high - node.a, Math.abs(node.a));
            case TIMES -> node.a > 0.0 ? Span.wide(own.low / node.a, own.high / node.a, 0.0) : node.a < 0.0 ? Span.wide(own.high / node.a, own.low / node.a, 0.0) : Span.ALL;
            case ADD -> Span.wide(own.low - other.hi, own.high - other.lo, Math.abs(other.hi) + Math.abs(other.lo));
            case CLAMP -> node.a <= node.b ? new Span(node.a, node.b).and(own) : Span.ALL;
            case SQUEEZE -> new Span(-1.0, 1.0);
            case MIN -> node.a == -inf ? new Span(own.low, Math.min(own.high, other.hi)) : Span.ALL;
            case MAX -> node.a == inf ? new Span(Math.max(own.low, other.lo), own.high) : Span.ALL;
            case RANGE -> j > 0 ? own : new Span(node.a == -inf ? node.b : node.a, node.b == inf ? node.a : node.b);
            default -> Span.ALL;
        };
        // a choice above can depend on this very input
        Span asked = null;
        for (final Set<Literal> term : this.demand.getOrDefault(node, Mask.ALL).terms) {
            Span one = Span.ALL;
            for (final Literal literal : term) {
                if (literal.test.input == input) {
                    final Test test = literal.test;
                    one = one.and(test.greater ? literal.holds ? new Span(test.a, inf) : new Span(-inf, test.a) : literal.holds ? new Span(test.a, test.b) : Span.ALL);
                }
            }
            asked = asked == null ? one : asked.or(one);
        }
        final Span span = asked == null ? here : here.and(asked);
        return span.low == span.low && span.high == span.high && span.low <= span.high ? span : Span.ALL;
    }

    // ---- what is needed where

    private void analyse(final List<Node> roots) {
        final Map<Node, Integer> uses = new IdentityHashMap<>();
        final List<Node> order = new ArrayList<>();
        for (final Node node : Program.below(roots)) {
            if (varies(node) || roots.contains(node)) {
                order.add(node);
                for (final Node input : Set.copyOf(List.of(node.in))) {
                    uses.merge(input, 1, Integer::sum);
                }
            }
        }
        for (final Node node : order) {
            if (roots.contains(node) || expensive(node) || uses.getOrDefault(node, 0) > 1) {
                this.stored.add(node);
            }
            if (node.op == Node.Op.WEIRD && varies(node.in[0])) {
                this.stored.add(node.in[0]);
            }
            final Test test = test(node);
            if (test != null) {
                this.tests.put(node, test);
                if (varies(test.input)) {
                    this.stored.add(test.input);
                }
            }
        }
        for (final Node root : roots) {
            this.demand.put(root, Mask.ALL);
        }
        for (int i = order.size() - 1; i >= 0; --i) {
            final Node node = order.get(i);
            final Mask here = this.demand.get(node);
            final Test test = this.tests.get(node);
            for (int j = 0; j < node.in.length; ++j) {
                Mask more = here;
                if (j > 0 && test != null) {
                    more = here.and(new Literal(test, node.op == Node.Op.RANGE && j == 1));
                }
                this.demand.merge(node.in[j], more, Mask::or);
            }
        }
    }

    private static Test test(final Node node) {
        return switch (node.op) {
            case RANGE -> leadsToExpensive(node.in[1]) || leadsToExpensive(node.in[2]) ? new Test(node.in[0], false, node.a, node.b) : null;
            case MIN -> {
                final double limit = Double.isInfinite(node.a) ? node.b : node.a;
                yield !Double.isInfinite(limit) && leadsToExpensive(node.in[1]) ? new Test(node.in[0], false, Double.NEGATIVE_INFINITY, limit) : null;
            }
            case MAX -> {
                final double limit = Double.isInfinite(node.a) ? node.b : node.a;
                yield !Double.isInfinite(limit) && leadsToExpensive(node.in[1]) ? new Test(node.in[0], true, limit, 0.0) : null;
            }
            default -> null;
        };
    }

    /** The nodes with arrays that the code for a node reads. */
    private void reads(final Node node, final Set<Node> to) {
        for (final Node input : node.in) {
            if (varies(input)) {
                if (this.stored.contains(input)) {
                    to.add(input);
                } else {
                    this.reads(input, to);
                }
            }
        }
    }

    /**
     * Puts the steps for a value behind the others. False if that needs a value which is waiting for this one; a mask can do without such a test.
     * It is a larger one then, and at the heights in between nobody uses the result.
     */
    private boolean value(final Node node) {
        if (this.done.contains(node)) {
            return true;
        }
        if (!this.active.add(node)) {
            return false;
        }
        final Set<Node> inputs = new LinkedHashSet<>();
        this.reads(node, inputs);
        for (final Node input : inputs) {
            if (!this.value(input)) {
                this.active.remove(node);
                return false;
            }
        }
        final int mask = this.mask(this.demand.get(node));
        this.active.remove(node);
        this.maskOf.put(node, mask);
        this.steps.add(new Values(node, mask));
        this.done.add(node);
        return true;
    }

    private int mask(final Mask wanted) {
        final Set<Test> missing = new HashSet<>();
        final List<Test> all = new ArrayList<>();
        for (final Set<Literal> term : wanted.terms) {
            for (final Literal literal : term) {
                if (!all.contains(literal.test)) {
                    all.add(literal.test);
                }
            }
        }
        all.sort(java.util.Comparator.comparingInt(test -> test.input.id));
        for (final Test test : all) {
            if (!this.test(test)) {
                missing.add(test);
            }
        }
        final Mask mask = missing.isEmpty() ? wanted : wanted.without(missing);
        Integer number = this.masks.get(mask);
        if (number == null) {
            number = this.masks.size();
            this.masks.put(mask, number);
            this.steps.add(new Combine(number, mask));
        }
        return number;
    }

    private boolean test(final Test test) {
        if (this.bits.containsKey(test)) {
            return true;
        }
        int mask = 0;
        if (varies(test.input)) {
            if (!this.value(test.input)) {
                return false;
            }
            mask = this.maskOf.get(test.input);
        }
        if (!this.bits.containsKey(test)) {
            final int number = this.bits.size();
            this.bits.put(test, number);
            this.steps.add(new Bits(test, number, mask));
        }
        return true;
    }

    /** Values that are no longer read give their array to the next ones. */
    private void arrays() {
        final Map<Node, Integer> last = new IdentityHashMap<>();
        for (int i = 0; i < this.steps.size(); ++i) {
            final Set<Node> reads = new LinkedHashSet<>();
            switch (this.steps.get(i)) {
                case Values values -> {
                    this.reads(values.node, reads);
                    reads.add(values.node);
                }
                case Bits test -> reads.add(test.test.input);
                default -> {
                }
            }
            for (final Node node : reads) {
                last.put(node, i);
            }
        }
        final List<Integer> free = new ArrayList<>();
        int count = 0;
        final Map<Integer, List<Node>> ends = new HashMap<>();
        last.forEach((node, i) -> ends.computeIfAbsent(i, key -> new ArrayList<>()).add(node));
        for (int i = 0; i < this.steps.size(); ++i) {
            if (this.steps.get(i) instanceof Values values && !this.output.containsKey(values.node)) {
                this.arrays.put(values.node, free.isEmpty() ? count++ : free.removeLast());
            }
            for (final Node node : ends.getOrDefault(i, List.of())) {
                final Integer array = this.arrays.get(node);
                if (array != null) {
                    free.add(array);
                }
            }
        }
        this.maker.arrays = Math.max(this.maker.arrays, count);
        this.maker.masks = Math.max(this.maker.masks, this.masks.size());
        this.maker.tests = Math.max(this.maker.tests, this.bits.size());
    }

    // ---- code

    // locals of all methods here
    private static final int PART = 1, C = 2, X = 3, Z = 4, ROW = 5, RUNS = 6, FREE = 7;

    private String write() {
        final List<String> methods = new ArrayList<>();
        for (int from = 0; from < this.steps.size(); from += STEPS) {
            final String name = this.maker.name("column");
            methods.add(name);
            // the methods of the steps are written first: one method at a time
            final List<Step> some = this.steps.subList(from, Math.min(this.steps.size(), from + STEPS));
            final List<String> loops = new ArrayList<>();
            for (final Step step : some) {
                loops.add(this.loop(step));
            }
            final MethodVisitor to = this.maker.method(ACC_FINAL, name, "(IIII[D)V");
            for (int i = 0; i < some.size(); ++i) {
                this.step(to, some.get(i), loops.get(i));
            }
            to.visitInsn(RETURN);
            Maker.end(to);
        }
        // the same node for several interpolated values
        final List<int[]> copies = new ArrayList<>();
        for (final int i : this.outputs) {
            final int from = this.output.get(this.rootOf.get(i));
            if (from != i) {
                copies.add(new int[]{from, i});
            }
        }
        if (methods.size() == 1 && copies.isEmpty()) {
            return methods.getFirst();
        }
        final String name = this.maker.name("columns");
        final MethodVisitor to = this.maker.method(ACC_FINAL, name, "(IIII[D)V");
        for (final String method : methods) {
            to.visitVarInsn(ALOAD, 0);
            for (int i = PART; i <= Z; ++i) {
                to.visitVarInsn(ILOAD, i);
            }
            to.visitVarInsn(ALOAD, ROW);
            to.visitMethodInsn(INVOKEVIRTUAL, this.maker.name, method, "(IIII[D)V", false);
        }
        for (final int[] copy : copies) {
            to.visitVarInsn(ALOAD, 0);
            to.visitLdcInsn(copy[0]);
            to.visitLdcInsn(copy[1]);
            to.visitVarInsn(ILOAD, C);
            to.visitVarInsn(ILOAD, PART);
            to.visitMethodInsn(INVOKEVIRTUAL, Maker.FILLER, "copy", "(IIII)V", false);
        }
        to.visitInsn(RETURN);
        Maker.end(to);
        return name;
    }

    private static void number(final MethodVisitor to, final int value) {
        to.visitLdcInsn(value);
    }

    private static void field(final MethodVisitor to, final String name, final String type) {
        to.visitVarInsn(ALOAD, 0);
        to.visitFieldInsn(GETFIELD, Maker.FILLER, name, type);
    }

    private static void runs(final MethodVisitor to, final int mask) {
        field(to, "runs", "[[I");
        number(to, mask);
        to.visitInsn(AALOAD);
    }

    /** The array of a stored node on the stack; for interpolated values the place of the column in it is {@link #base}. */
    private void array(final MethodVisitor to, final Node node) {
        final Integer corner = this.output.get(node);
        field(to, corner != null ? "corners" : "arrays", "[[D");
        number(to, corner != null ? corner : this.arrays.get(node));
        to.visitInsn(AALOAD);
    }

    private void base(final MethodVisitor to) {
        to.visitVarInsn(ILOAD, C);
        number(to, this.grid.cornersY());
        to.visitInsn(IMUL);
        if (this.grid.parts() > 1) {
            to.visitVarInsn(ILOAD, PART);
            number(to, 64);
            to.visitInsn(IMUL);
            to.visitInsn(IADD);
        }
    }

    /** A method with a loop over the wanted heights, or null if none is needed. */
    private String loop(final Step step) {
        final Node node;
        final Test test;
        switch (step) {
            case Values values -> {
                node = values.node;
                test = null;
                if (this.ready(node)) {
                    return null;
                }
            }
            case Bits bits -> {
                node = bits.test.input;
                test = bits.test;
                if (!varies(node)) {
                    return null;
                }
            }
            default -> {
                return null;
            }
        }
        final String name = this.maker.name(test == null ? "loop" : "test");
        final MethodVisitor to = this.maker.method(ACC_FINAL, name, "(IIII[D[I)" + (test == null ? "V" : "J"));
        final Loop code = new Loop(to, test == null ? node : null);
        final int base = code.local(1);
        this.base(to);
        to.visitVarInsn(ISTORE, base);
        code.base = base;
        int out = 0;
        int bits = 0;
        if (test == null) {
            this.array(to, node);
            out = code.local(1);
            to.visitVarInsn(ASTORE, out);
            code.before(node);
        } else {
            code.before(List.of(node));
            bits = code.local(2);
            to.visitInsn(LCONST_0);
            to.visitVarInsn(LSTORE, bits);
        }
        final int r = code.local(1);
        final int end = code.local(1);
        final int i = code.local(1);
        final int until = code.local(1);
        code.i = i;
        // for (r = 1, end = runs[0] * 2; r < end; r += 2) for (i = runs[r], until = runs[r + 1]; i < until; ++i)
        code.number(1);
        to.visitVarInsn(ISTORE, r);
        to.visitVarInsn(ALOAD, RUNS);
        code.number(0);
        to.visitInsn(IALOAD);
        code.number(1);
        to.visitInsn(ISHL);
        to.visitVarInsn(ISTORE, end);
        final Label outer = new Label();
        final Label finished = new Label();
        final Label inner = new Label();
        final Label next = new Label();
        to.visitLabel(outer);
        to.visitVarInsn(ILOAD, r);
        to.visitVarInsn(ILOAD, end);
        to.visitJumpInsn(IF_ICMPGE, finished);
        to.visitVarInsn(ALOAD, RUNS);
        to.visitVarInsn(ILOAD, r);
        to.visitInsn(IALOAD);
        to.visitVarInsn(ISTORE, i);
        to.visitVarInsn(ALOAD, RUNS);
        to.visitVarInsn(ILOAD, r);
        code.number(1);
        to.visitInsn(IADD);
        to.visitInsn(IALOAD);
        to.visitVarInsn(ISTORE, until);
        to.visitLabel(inner);
        to.visitVarInsn(ILOAD, i);
        to.visitVarInsn(ILOAD, until);
        to.visitJumpInsn(IF_ICMPGE, next);
        final Map<Node, Integer> known = new IdentityHashMap<>(code.locals);
        if (test == null) {
            to.visitVarInsn(ALOAD, out);
            code.at(this.output.containsKey(node));
            code.expression(node);
            to.visitInsn(DASTORE);
        } else {
            final Label no = new Label();
            code.value(node);
            if (test.greater) {
                code.number(test.a);
                to.visitInsn(DCMPL);
                to.visitJumpInsn(IFLE, no);
            } else {
                final boolean from = test.a != Double.NEGATIVE_INFINITY;
                if (from) {
                    code.keep(node);
                    code.value(node);
                    code.number(test.a);
                    to.visitInsn(DCMPL);
                    to.visitJumpInsn(IFLT, no);
                    code.value(node);
                }
                code.number(test.b);
                to.visitInsn(DCMPG);
                to.visitJumpInsn(IFGE, no);
            }
            to.visitVarInsn(LLOAD, bits);
            to.visitInsn(LCONST_1);
            to.visitVarInsn(ILOAD, i);
            to.visitInsn(LSHL);
            to.visitInsn(LOR);
            to.visitVarInsn(LSTORE, bits);
            to.visitLabel(no);
        }
        code.locals = known;
        to.visitIincInsn(i, 1);
        to.visitJumpInsn(GOTO, inner);
        to.visitLabel(next);
        to.visitIincInsn(r, 2);
        to.visitJumpInsn(GOTO, outer);
        to.visitLabel(finished);
        if (test == null) {
            to.visitInsn(RETURN);
        } else {
            to.visitVarInsn(LLOAD, bits);
            to.visitInsn(LRETURN);
        }
        Maker.end(to);
        return name;
    }

    /** Whether there is a ready method for a whole column of this node. */
    private boolean ready(final Node node) {
        return switch (node.op) {
            case NOISE -> !node.in[0].usesY && !node.in[2].usesY && !node.in[1].usesXz;
            case BLENDED, WEIRD -> true;
            case OPAQUE -> node.in[1].op == Node.Op.Y;
            default -> false;
        };
    }

    private void step(final MethodVisitor to, final Step step, final String loop) {
        switch (step) {
            case Combine combine -> this.combine(to, combine);
            case Bits bits -> {
                field(to, "tests", "[J");
                number(to, bits.number);
                if (loop != null) {
                    to.visitVarInsn(ALOAD, 0);
                    for (int i = PART; i <= Z; ++i) {
                        to.visitVarInsn(ILOAD, i);
                    }
                    to.visitVarInsn(ALOAD, ROW);
                    runs(to, bits.mask);
                    to.visitMethodInsn(INVOKEVIRTUAL, this.maker.name, loop, "(IIII[D[I)J", false);
                } else if (bits.test.input.usesY) {
                    // only the height decides
                    final double[][] table = this.maker.table(bits.test.input);
                    final long[] masks = new long[table.length];
                    for (int part = 0; part < masks.length; ++part) {
                        for (int i = 0; i < 64; ++i) {
                            masks[part] |= bits.test.holds(table[part][i]) ? 1L << i : 0L;
                        }
                    }
                    this.maker.constant(to, masks, long[].class);
                    to.visitVarInsn(ILOAD, PART);
                    to.visitInsn(LALOAD);
                } else {
                    // only the column decides
                    final Loop code = new Loop(to, null);
                    code.before(List.of(bits.test.input));
                    code.value(bits.test.input);
                    code.number(bits.test.a);
                    code.number(bits.test.b);
                    code.number(bits.test.greater ? 1 : 0);
                    to.visitMethodInsn(INVOKESTATIC, Code.PACKAGE + "Support", "test", "(DDDI)J", false);
                }
                to.visitInsn(LASTORE);
            }
            case Values values -> {
                final Node node = values.node;
                final Label skip = new Label();
                if (values.mask != 0) {
                    runs(to, values.mask);
                    to.visitInsn(ICONST_0);
                    to.visitInsn(IALOAD);
                    to.visitJumpInsn(IFEQ, skip);
                }
                if (loop != null) {
                    to.visitVarInsn(ALOAD, 0);
                    for (int i = PART; i <= Z; ++i) {
                        to.visitVarInsn(ILOAD, i);
                    }
                    to.visitVarInsn(ALOAD, ROW);
                    runs(to, values.mask);
                    to.visitMethodInsn(INVOKEVIRTUAL, this.maker.name, loop, "(IIII[D[I)V", false);
                } else {
                    this.column(to, node, values.mask);
                }
                to.visitLabel(skip);
            }
        }
    }

    private void column(final MethodVisitor to, final Node node, final int mask) {
        final Loop code = new Loop(to, node);
        final boolean corner = this.output.containsKey(node);
        final int parts = this.grid.parts();
        switch (node.op) {
            case NOISE -> {
                final Samples[] samples = new Samples[parts];
                for (int part = 0; part < parts; ++part) {
                    samples[part] = Samples.of((NoiseData) node.ref, this.maker.heights(node.in[1], part));
                }
                this.maker.constant(to, this.maker.shared(node, samples), Samples[].class);
                to.visitVarInsn(ILOAD, PART);
                to.visitInsn(AALOAD);
                code.value(node.in[0]);
                code.value(node.in[2]);
                runs(to, mask);
                this.array(to, node);
                this.at(to, corner);
                field(to, "second", "[D");
                to.visitMethodInsn(INVOKESTATIC, Code.PACKAGE + "Kernels", "column", "(L" + Code.PACKAGE + "Samples;DD[I[DI[D)V", false);
            }
            case BLENDED -> {
                final BlendedData.Row[] rows = new BlendedData.Row[parts];
                for (int part = 0; part < parts; ++part) {
                    rows[part] = ((BlendedData) node.ref).row(Arrays.stream(this.maker.heights(node.in[1], part)).mapToInt(y -> (int) y).toArray());
                }
                this.maker.constant(to, this.maker.shared(node, rows), BlendedData.Row[].class);
                to.visitVarInsn(ILOAD, PART);
                to.visitInsn(AALOAD);
                code.whole(node.in[0]);
                code.whole(node.in[2]);
                runs(to, mask);
                this.array(to, node);
                this.at(to, corner);
                field(to, "blend", "L" + Code.PACKAGE + "BlendedData$Work;");
                to.visitMethodInsn(INVOKESTATIC, Code.PACKAGE + "BlendedData", "column",
                    "(L" + Code.PACKAGE + "BlendedData$Row;II[I[DIL" + Code.PACKAGE + "BlendedData$Work;)V", false);
            }
            case OPAQUE -> {
                this.maker.constant(to, node.ref, net.minecraft.world.level.levelgen.DensityFunction.class);
                code.whole(node.in[0]);
                code.whole(node.in[2]);
                number(to, this.grid.minY());
                to.visitVarInsn(ILOAD, PART);
                number(to, 64 * this.grid.cellHeight());
                to.visitInsn(IMUL);
                to.visitInsn(IADD);
                number(to, this.grid.cellHeight());
                runs(to, mask);
                this.array(to, node);
                this.at(to, corner);
                to.visitMethodInsn(INVOKESTATIC, Code.PACKAGE + "Support", "column", "(Lnet/minecraft/world/level/levelgen/DensityFunction;IIII[I[DI)V", false);
            }
            case WEIRD -> {
                final Weird[] weird = new Weird[parts];
                for (int part = 0; part < parts; ++part) {
                    weird[part] = new Weird((int) node.a, (NoiseData) node.ref, this.maker.heights(node.in[2], part));
                }
                this.maker.constant(to, this.maker.shared(node, weird), Weird[].class);
                to.visitVarInsn(ILOAD, PART);
                to.visitInsn(AALOAD);
                code.whole(node.in[1]);
                code.whole(node.in[3]);
                runs(to, mask);
                final Node value = node.in[0];
                if (varies(value)) {
                    this.array(to, value);
                    this.at(to, this.output.containsKey(value));
                } else if (value.usesY) {
                    this.maker.constant(to, this.maker.table(value), double[][].class);
                    to.visitVarInsn(ILOAD, PART);
                    to.visitInsn(AALOAD);
                    to.visitInsn(ICONST_0);
                } else {
                    to.visitVarInsn(ALOAD, 0);
                    code.value(value);
                    to.visitMethodInsn(INVOKEVIRTUAL, Maker.FILLER, "same", "(D)[D", false);
                    to.visitInsn(ICONST_0);
                }
                this.array(to, node);
                this.at(to, corner);
                field(to, "second", "[D");
                field(to, "list", "[I");
                to.visitMethodInsn(INVOKESTATIC, Code.PACKAGE + "Weird", "column", "(L" + Code.PACKAGE + "Weird;II[I[DI[DI[D[I)V", false);
            }
            default -> throw new IllegalStateException(node.toString());
        }
    }

    private void at(final MethodVisitor to, final boolean corner) {
        if (corner) {
            this.base(to);
        } else {
            to.visitInsn(ICONST_0);
        }
    }

    /** masks[mask] = ..., and the runs of it. */
    private void combine(final MethodVisitor to, final Combine combine) {
        to.visitVarInsn(ALOAD, 0);
        number(to, combine.mask);
        boolean first = true;
        for (final Set<Literal> term : combine.from.terms) {
            boolean start = true;
            for (final Literal literal : term) {
                field(to, "tests", "[J");
                number(to, this.bits.get(literal.test));
                to.visitInsn(LALOAD);
                if (!literal.holds) {
                    to.visitLdcInsn(-1L);
                    to.visitInsn(LXOR);
                }
                if (!start) {
                    to.visitInsn(LAND);
                }
                start = false;
            }
            if (!first) {
                to.visitInsn(LOR);
            }
            first = false;
        }
        to.visitMethodInsn(INVOKEVIRTUAL, Maker.FILLER, "mask", "(IJ)V", false);
    }

    /** Code for one height of a column. */
    private final class Loop extends Code {
        private final Node self; // calculated here, so it is no leaf
        private final Map<Node, Integer> references = new IdentityHashMap<>();
        int base;
        int i = -1;

        Loop(final MethodVisitor to, final Node self) {
            super(ColumnMaker.this.maker, to, 40);
            this.self = self;
        }

        @Override
        double test(final Node node) {
            final Test test = ColumnMaker.this.tests.get(node);
            return test == null || node.op == Node.Op.RANGE ? node.a : test.greater ? test.a : test.b;
        }

        @Override
        boolean leaf(final Node node) {
            return node != this.self && (ColumnMaker.this.stored.contains(node) || node.usesY && !node.usesXz) || node.usesXz && !node.usesY && Maker.heavy(node);
        }

        @Override
        void load(final Node node) {
            if (!node.usesY) {
                this.to.visitVarInsn(ALOAD, ROW);
                this.number(this.maker.row(node));
                this.to.visitInsn(DALOAD);
                return;
            }
            final Integer reference = this.references.get(node);
            if (reference == null) {
                throw new IllegalStateException("not loaded: " + node);
            }
            this.to.visitVarInsn(ALOAD, reference);
            this.at(node.usesXz && ColumnMaker.this.output.containsKey(node));
            this.to.visitInsn(DALOAD);
        }

        void at(final boolean corner) {
            this.to.visitVarInsn(ILOAD, this.i);
            if (corner) {
                this.to.visitVarInsn(ILOAD, this.base);
                this.to.visitInsn(IADD);
            }
        }

        @Override
        void position(final Node node) {
            switch (node.op) {
                case X -> this.to.visitVarInsn(ILOAD, X);
                case Z -> this.to.visitVarInsn(ILOAD, Z);
                default -> {
                    this.load(node);
                    this.to.visitInsn(D2I);
                }
            }
        }

        void whole(final Node node) {
            if (node.op == Node.Op.CONST) {
                this.number((int) node.a);
            } else {
                this.position(node);
            }
        }

        /** Loads what the node reads into local variables. */
        void before(final Node node) {
            this.before(List.of(node.in));
        }

        void before(final List<Node> nodes) {
            final Set<Node> arrays = new LinkedHashSet<>();
            final List<Node> fixed = new ArrayList<>();
            for (final Node node : nodes) {
                this.collect(node, arrays, fixed);
            }
            for (final Node node : arrays) {
                if (node.usesXz) {
                    ColumnMaker.this.array(this.to, node);
                } else {
                    this.maker.constant(this.to, this.maker.table(node), double[][].class);
                    this.to.visitVarInsn(ILOAD, PART);
                    this.to.visitInsn(AALOAD);
                }
                final int local = this.local(1);
                this.to.visitVarInsn(ASTORE, local);
                this.references.put(node, local);
            }
            for (final Node node : fixed) {
                if (!this.locals.containsKey(node)) {
                    this.expression(node);
                    this.keep(node);
                }
            }
        }

        private void collect(final Node node, final Set<Node> arrays, final List<Node> fixed) {
            if (node.usesY && !node.usesXz || varies(node) && ColumnMaker.this.stored.contains(node) && node != this.self) {
                arrays.add(node);
            } else if (varies(node)) {
                for (final Node input : node.in) {
                    this.collect(input, arrays, fixed);
                }
            } else if (node.op != Node.Op.CONST && node.op != Node.Op.X && node.op != Node.Op.Z && !fixed.contains(node)) {
                fixed.add(node);
            }
        }
    }
}
