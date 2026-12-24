package weft.worldgen.compile;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Writes the bytecode that calculates nodes, inside of one method. What the method has already (tables, fields, coordinates) is known to
 * {@link #leaf}; a node used several times is calculated once, before its first use and never earlier than the choice that leads to it.
 */
abstract class Code implements Opcodes {
    static final String PACKAGE = "weft/worldgen/compile/";
    final Maker maker;
    final MethodVisitor to;
    private int nextLocal;
    /** Nodes in local variables. */
    Map<Node, Integer> locals = new IdentityHashMap<>();

    Code(final Maker maker, final MethodVisitor to, final int firstLocal) {
        this.maker = maker;
        this.to = to;
        this.nextLocal = firstLocal;
    }

    int local(final int size) {
        final int local = this.nextLocal;
        this.nextLocal += size;
        return local;
    }

    /** Whether {@link #load} has the node without calculating. */
    abstract boolean leaf(Node node);

    /** Puts the value of a leaf on the stack. */
    abstract void load(Node node);

    private boolean there(final Node node) {
        return node.op == Node.Op.CONST || this.locals.containsKey(node) || this.leaf(node);
    }

    // ---- which nodes

    private static List<Node> always(final Node node) {
        return switch (node.op) {
            case RANGE, MIN, MAX, MUL -> List.of(node.in[0]);
            default -> List.of(node.in);
        };
    }

    /** Nodes calculated whatever the choices say. */
    private Set<Node> strict(final Node node, final Map<Node, Set<Node>> done) {
        Set<Node> set = done.get(node);
        if (set != null) {
            return set;
        }
        set = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        if (!this.there(node)) {
            for (final Node input : always(node)) {
                set.addAll(this.strict(input, done));
            }
            switch (node.op) {
                case RANGE -> {
                    final Set<Node> both = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
                    both.addAll(this.strict(node.in[1], done));
                    both.retainAll(this.strict(node.in[2], done));
                    set.addAll(both);
                }
                case MIN, MAX -> {
                    if (this.plain(node)) {
                        set.addAll(this.strict(node.in[1], done));
                    }
                }
                case MUL -> {
                    if (cheap(node.in[1], this)) {
                        set.addAll(this.strict(node.in[1], done));
                    }
                }
                default -> {
                }
            }
            set.add(node);
        }
        done.put(node, set);
        return set;
    }

    /** With which limit the first value of a minimum or maximum decides alone, or an infinite one. */
    double test(final Node node) {
        return Double.isInfinite(node.a) && !cheap(node.in[1], this) ? node.b : node.a;
    }

    private boolean plain(final Node node) {
        return Double.isInfinite(this.test(node));
    }

    static boolean cheap(final Node node, final Code code) {
        return switch (node.op) {
            case NOISE, BLENDED, ISLANDS, SPLINE, OPAQUE, WEIRD -> code != null && code.there(node);
            default -> {
                if (code != null && code.there(node)) {
                    yield true;
                }
                for (final Node input : node.in) {
                    if (!cheap(input, code)) {
                        yield false;
                    }
                }
                yield true;
            }
        };
    }

    private void count(final Node node, final Map<Node, int[]> uses) {
        if (this.there(node)) {
            return;
        }
        final int[] count = uses.computeIfAbsent(node, key -> new int[1]);
        if (count[0]++ == 0) {
            for (final Node input : node.in) {
                this.count(input, uses);
            }
        }
    }

    /** Puts what several of these need, and what one of them needs several times, into local variables. */
    void prepare(final List<Node> roots) {
        final Map<Node, int[]> uses = new IdentityHashMap<>();
        final Map<Node, Set<Node>> done = new IdentityHashMap<>();
        final Set<Node> strict = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        for (final Node root : roots) {
            this.count(root, uses);
            strict.addAll(this.strict(root, done));
        }
        for (final Node node : Program.below(roots)) {
            final int[] count = uses.get(node);
            if (count != null && count[0] > 1 && strict.contains(node) && !this.there(node)) {
                this.value(node);
                this.keep(node);
            }
        }
    }

    /** Calculates the node; the value is on the stack. */
    void expression(final Node node) {
        this.prepare(List.of(node));
        this.value(node);
    }

    /** From the stack to a new local variable. */
    int keep(final Node node) {
        final int local = this.local(2);
        this.to.visitVarInsn(DSTORE, local);
        this.locals.put(node, local);
        return local;
    }

    /** One side of a choice: what is calculated there is forgotten afterwards. */
    private void side(final Node node) {
        final Map<Node, Integer> before = this.locals;
        this.locals = new IdentityHashMap<>(before);
        this.expression(node);
        this.locals = before;
    }

    // ---- values

    void number(final double value) {
        if (Double.doubleToRawLongBits(value) == 0L) {
            this.to.visitInsn(DCONST_0);
        } else if (value == 1.0) {
            this.to.visitInsn(DCONST_1);
        } else {
            this.to.visitLdcInsn(value);
        }
    }

    void number(final int value) {
        if (value >= -1 && value <= 5) {
            this.to.visitInsn(ICONST_0 + value);
        } else if (value >= Byte.MIN_VALUE && value <= Byte.MAX_VALUE) {
            this.to.visitIntInsn(BIPUSH, value);
        } else if (value >= Short.MIN_VALUE && value <= Short.MAX_VALUE) {
            this.to.visitIntInsn(SIPUSH, value);
        } else {
            this.to.visitLdcInsn(value);
        }
    }

    void number(final long value) {
        if (value == 0L) {
            this.to.visitInsn(LCONST_0);
        } else {
            this.to.visitLdcInsn(value);
        }
    }

    private void toInt(final Node node) {
        if (node.op == Node.Op.CONST) {
            this.number((int) node.a);
        } else {
            this.position(node);
        }
    }

    /** Puts a position (an int) on the stack. */
    abstract void position(Node node);

    private void call(final String owner, final String name, final String descriptor) {
        this.to.visitMethodInsn(INVOKESTATIC, owner, name, descriptor, false);
    }

    /** Leaves the value on the stack. */
    void value(final Node n) {
        if (n.op == Node.Op.CONST) {
            this.number(n.a);
            return;
        }
        final Integer local = this.locals.get(n);
        if (local != null) {
            this.to.visitVarInsn(DLOAD, local);
            return;
        }
        if (this.leaf(n)) {
            this.load(n);
            return;
        }
        final MethodVisitor to = this.to;
        switch (n.op) {
            case X, Y, Z -> {
                this.position(n);
                to.visitInsn(I2D);
            }
            case GRADIENT -> {
                this.toInt(n.in[0]);
                this.number((int) n.a);
                this.number((int) n.b);
                this.number(n.c);
                this.number(n.d);
                this.call(PACKAGE + "Support", "gradient", "(IIIDD)D");
            }
            case NOISE -> {
                this.maker.constant(to, n.ref, NoiseData.class);
                this.value(n.in[0]);
                this.value(n.in[1]);
                this.value(n.in[2]);
                this.call(PACKAGE + "Support", "point", "(L" + PACKAGE + "NoiseData;DDD)D");
            }
            case BLENDED -> {
                this.maker.constant(to, n.ref, BlendedData.class);
                this.toInt(n.in[0]);
                this.toInt(n.in[1]);
                this.toInt(n.in[2]);
                this.call(PACKAGE + "Support", "blended", "(L" + PACKAGE + "BlendedData;III)D");
            }
            case ISLANDS -> {
                this.maker.constant(to, n.ref, IslandData.class);
                this.toInt(n.in[0]);
                this.toInt(n.in[1]);
                to.visitVarInsn(ALOAD, 0);
                this.call(PACKAGE + "Support", "islands", "(L" + PACKAGE + "IslandData;IIL" + PACKAGE + "Filler;)D");
            }
            case OPAQUE -> {
                this.maker.constant(to, n.ref, net.minecraft.world.level.levelgen.DensityFunction.class);
                this.toInt(n.in[0]);
                this.toInt(n.in[1]);
                this.toInt(n.in[2]);
                this.call(PACKAGE + "Support", "opaque", "(Lnet/minecraft/world/level/levelgen/DensityFunction;III)D");
            }
            case SPLINE -> {
                final StringBuilder descriptor = new StringBuilder("(");
                for (final Node input : n.in) {
                    this.value(input);
                    to.visitInsn(D2F);
                    descriptor.append('F');
                }
                to.visitMethodInsn(INVOKESTATIC, this.maker.name, this.maker.spline((SplineData) n.ref, n.in.length), descriptor.append(")F").toString(), false);
                to.visitInsn(F2D);
            }
            case WEIRD -> {
                this.maker.constant(to, n.ref, NoiseData.class);
                this.value(n.in[0]);
                this.toInt(n.in[1]);
                this.toInt(n.in[2]);
                this.toInt(n.in[3]);
                this.number((int) n.a);
                this.call(PACKAGE + "Support", "weird", "(L" + PACKAGE + "NoiseData;DIIII)D");
            }
            case TIMES -> {
                this.value(n.in[0]);
                this.number(n.a);
                to.visitInsn(DMUL);
            }
            case PLUS -> {
                this.value(n.in[0]);
                this.number(n.a);
                to.visitInsn(DADD);
            }
            case ADD -> {
                this.value(n.in[0]);
                this.value(n.in[1]);
                to.visitInsn(DADD);
            }
            case MUL -> {
                final Label zero = new Label();
                final Label end = new Label();
                this.value(n.in[0]);
                to.visitInsn(DUP2);
                to.visitInsn(DCONST_0);
                to.visitInsn(DCMPL);
                to.visitJumpInsn(IFEQ, zero);
                if (cheap(n.in[1], this)) {
                    this.value(n.in[1]); // its parts were prepared together with the rest
                } else {
                    this.side(n.in[1]);
                }
                to.visitInsn(DMUL);
                to.visitJumpInsn(GOTO, end);
                to.visitLabel(zero);
                to.visitInsn(POP2);
                to.visitInsn(DCONST_0);
                to.visitLabel(end);
            }
            case MIN, MAX -> {
                final String name = n.op == Node.Op.MIN ? "min" : "max";
                this.value(n.in[0]);
                if (this.plain(n)) {
                    this.value(n.in[1]);
                    this.call("java/lang/Math", name, "(DD)D");
                } else {
                    final Label end = new Label();
                    to.visitInsn(DUP2);
                    this.number(this.test(n));
                    to.visitInsn(n.op == Node.Op.MIN ? DCMPG : DCMPL);
                    to.visitJumpInsn(n.op == Node.Op.MIN ? IFLT : IFGT, end);
                    this.side(n.in[1]);
                    this.call("java/lang/Math", name, "(DD)D");
                    to.visitLabel(end);
                }
            }
            case ABS -> {
                this.value(n.in[0]);
                this.call("java/lang/Math", "abs", "(D)D");
            }
            case SQUARE -> {
                this.value(n.in[0]);
                to.visitInsn(DUP2);
                to.visitInsn(DMUL);
            }
            case CUBE, SQUEEZE, CLAMP, HALF, QUARTER -> {
                this.value(n.in[0]);
                if (n.op == Node.Op.CLAMP) {
                    this.number(n.a);
                    this.number(n.b);
                    this.call(PACKAGE + "Support", "clamp", "(DDD)D");
                } else {
                    this.call(PACKAGE + "Support", n.op.name().toLowerCase(java.util.Locale.ROOT), "(D)D");
                }
            }
            case RANGE -> {
                final Label outside = new Label();
                final Label end = new Label();
                final boolean from = n.a != Double.NEGATIVE_INFINITY;
                final boolean until = n.b != Double.POSITIVE_INFINITY;
                this.value(n.in[0]);
                if (from && until) {
                    final Label second = new Label();
                    to.visitInsn(DUP2);
                    this.number(n.a);
                    to.visitInsn(DCMPL);
                    to.visitJumpInsn(IFGE, second);
                    to.visitInsn(POP2);
                    to.visitJumpInsn(GOTO, outside);
                    to.visitLabel(second);
                }
                if (until) {
                    this.number(n.b);
                    to.visitInsn(DCMPG);
                    to.visitJumpInsn(IFGE, outside);
                } else {
                    this.number(n.a);
                    to.visitInsn(DCMPL);
                    to.visitJumpInsn(IFLT, outside);
                }
                this.side(n.in[1]);
                to.visitJumpInsn(GOTO, end);
                to.visitLabel(outside);
                this.side(n.in[2]);
                to.visitLabel(end);
            }
            default -> throw new IllegalStateException(n.toString());
        }
    }

    // ---- bits of methods

    void field(final int opcode, final String name, final String descriptor) {
        this.to.visitFieldInsn(opcode, this.maker.name, name, descriptor);
    }

    /** Names for fields and methods. */
    static final class Names {
        private final Map<String, Integer> next = new HashMap<>();

        String of(final String what) {
            return what + this.next.merge(what, 1, Integer::sum);
        }
    }
}
