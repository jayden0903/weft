package weft.worldgen.compile;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Writes the code for the blocks inside of the cells. */
final class CellMaker implements Opcodes {
    private final Maker maker;
    private final Grid grid;

    CellMaker(final Maker maker) {
        this.maker = maker;
        this.grid = maker.grid;
    }

    void make() {
        this.densities();
        this.bounds();
        this.block("barrier", this.maker.program.barrier);
        this.toggles();
        this.block("veinRidged", this.maker.program.veinRidged);
        this.block("veinGap", this.maker.program.veinGap);
    }

    /** void density(variant, c, x0, y0, z0, out). The variant has for each choice a digit to base 3: 0 not decided, 1 inside, 2 outside. */
    private void densities() {
        final List<Plan.Choice> choices = this.maker.plan.choices;
        int count = 1;
        for (final Plan.Choice ignored : choices) {
            count *= 3;
        }
        final String[] methods = new String[count];
        for (int variant = 0; variant < count; ++variant) {
            int rest = variant;
            Node density = this.maker.program.density;
            final Map<Node, Integer> decided = new IdentityHashMap<>();
            for (final Plan.Choice choice : choices) {
                decided.put(choice.range(), rest % 3);
                rest /= 3;
            }
            density = this.decide(density, decided);
            methods[variant] = this.density(density, "between");
        }
        final MethodVisitor to = this.maker.method(ACC_FINAL, "density", "(IIIII[D)V");
        final Label[] labels = new Label[count];
        java.util.Arrays.setAll(labels, i -> new Label());
        to.visitVarInsn(ILOAD, 1);
        to.visitTableSwitchInsn(0, count - 1, labels[0], labels);
        for (int i = 0; i < count; ++i) {
            to.visitLabel(labels[i]);
            to.visitVarInsn(ALOAD, 0);
            for (int j = 2; j < 6; ++j) {
                to.visitVarInsn(ILOAD, j);
            }
            to.visitVarInsn(ALOAD, 6);
            to.visitMethodInsn(INVOKEVIRTUAL, this.maker.name, methods[i], "(IIII[D)V", false);
            to.visitInsn(RETURN);
        }
        Maker.end(to);
    }

    private Node decide(final Node node, final Map<Node, Integer> decided) {
        return this.maker.program.pool.replace(node, n -> switch (decided.getOrDefault(n, 0)) {
            case 1 -> this.decide(n.in[1], decided);
            case 2 -> this.decide(n.in[2], decided);
            default -> n;
        });
    }

    /** void bounds(c, out): what the density of a cell cannot be below and above. */
    private void bounds() {
        final int corners = this.maker.program.corners.size();
        final Shortcuts shortcuts = new Shortcuts(this.maker.program.pool, Math.max(1, corners));
        final Node low = shortcuts.bound(this.maker.program.density, false);
        final Node high = shortcuts.bound(this.maker.program.density, true);
        final MethodVisitor to = this.maker.method(ACC_FINAL, "bounds", "(I[D)V");
        final Map<Integer, Integer> places = new java.util.HashMap<>();
        final Code code = new Code(this.maker, to, 3) {
            @Override
            boolean leaf(final Node node) {
                return node.op == Node.Op.CORNER_VALUE;
            }

            @Override
            void load(final Node node) {
                to.visitVarInsn(DLOAD, places.get((int) node.a));
            }

            @Override
            void position(final Node node) {
                throw new IllegalStateException(node.toString());
            }
        };
        for (final Node node : Program.below(List.of(low, high))) {
            if (node.op == Node.Op.CORNER_VALUE && !places.containsKey((int) node.a)) {
                final int number = (int) node.a % corners;
                to.visitVarInsn(ALOAD, 0);
                code.number(number);
                to.visitVarInsn(ILOAD, 1);
                to.visitMethodInsn(INVOKEVIRTUAL, Maker.FILLER, "extremes", "(II)V", false);
                for (int i = 1; i <= 2; ++i) {
                    final int local = code.local(2);
                    to.visitVarInsn(ALOAD, 0);
                    to.visitFieldInsn(GETFIELD, Maker.FILLER, i == 1 ? "leastHere" : "mostHere", "D");
                    to.visitVarInsn(DSTORE, local);
                    places.put(number + i * corners, local);
                }
            }
        }
        to.visitVarInsn(ALOAD, 2);
        code.number(0);
        code.expression(low);
        to.visitInsn(DASTORE);
        to.visitVarInsn(ALOAD, 2);
        code.number(1);
        code.expression(high);
        to.visitInsn(DASTORE);
        to.visitInsn(RETURN);
        Maker.end(to);
    }

    private final Map<Node, String> known = new IdentityHashMap<>();

    /** void veinToggles(c, x0, y0, z0, out). The game asks for them block by block, which rounds differently. */
    private void toggles() {
        final String name = this.density(this.maker.program.veinToggle, "across");
        final MethodVisitor to = this.maker.method(ACC_FINAL, "veinToggles", "(IIII[D)V");
        to.visitVarInsn(ALOAD, 0);
        for (int i = 1; i < 5; ++i) {
            to.visitVarInsn(ILOAD, i);
        }
        to.visitVarInsn(ALOAD, 5);
        to.visitMethodInsn(INVOKEVIRTUAL, this.maker.name, name, "(IIII[D)V", false);
        to.visitInsn(RETURN);
        Maker.end(to);
    }

    /** A method (c, x0, y0, z0, out) for all blocks of a cell in the order y down, x, z. {@code between}: how the corners are interpolated. */
    private String density(final Node node, final String between) {
        final String existing = this.known.get(node);
        if (existing != null && between.equals("between")) {
            return existing;
        }
        {
            final String name = this.maker.name("cell");
            final MethodVisitor to = this.maker.method(ACC_FINAL, name, "(IIII[D)V");
            final Cell code = new Cell(to);
            for (final Node below : Program.below(List.of(node))) {
                if (below.op == Node.Op.CORNER_VALUE) {
                    final int number = (int) below.a;
                    to.visitVarInsn(ALOAD, 0);
                    code.number(number);
                    to.visitVarInsn(ILOAD, 1);
                    to.visitMethodInsn(INVOKEVIRTUAL, Maker.FILLER, between, "(II)[D", false);
                    final int local = code.local(1);
                    to.visitVarInsn(ASTORE, local);
                    code.values.put(below, local);
                }
            }
            final Label next = new Label();
            final Label end = new Label();
            to.visitInsn(ICONST_0);
            to.visitVarInsn(ISTORE, code.q);
            to.visitLabel(next);
            to.visitVarInsn(ILOAD, code.q);
            code.number(this.grid.blocks());
            to.visitJumpInsn(IF_ICMPGE, end);
            to.visitVarInsn(ALOAD, 5);
            to.visitVarInsn(ILOAD, code.q);
            code.expression(node);
            to.visitInsn(DASTORE);
            to.visitIincInsn(code.q, 1);
            to.visitJumpInsn(GOTO, next);
            to.visitLabel(end);
            to.visitInsn(RETURN);
            Maker.end(to);
            if (between.equals("between")) {
                this.known.put(node, name);
            }
            return name;
        }
    }

    /** All blocks of a cell: the locals are c, x0, y0, z0, out. */
    private final class Cell extends Code {
        final int q;
        final Map<Node, Integer> values = new IdentityHashMap<>();
        private final int layer = CellMaker.this.grid.cellWidth() * CellMaker.this.grid.cellWidth();

        Cell(final MethodVisitor to) {
            super(CellMaker.this.maker, to, 6);
            this.q = this.local(1);
        }

        @Override
        boolean leaf(final Node node) {
            return node.op == Node.Op.CORNER_VALUE || node.op == Node.Op.FLAT_VALUE;
        }

        @Override
        void load(final Node node) {
            if (node.op == Node.Op.FLAT_VALUE) {
                this.to.visitVarInsn(ALOAD, 0);
                this.x();
                this.z();
                CellMaker.this.flat(this, node);
            } else {
                this.to.visitVarInsn(ALOAD, this.values.get(node));
                this.to.visitVarInsn(ILOAD, this.q);
                this.to.visitInsn(DALOAD);
            }
        }

        private void x() {
            this.to.visitVarInsn(ILOAD, 2);
            this.to.visitVarInsn(ILOAD, this.q);
            this.number(this.layer - 1);
            this.to.visitInsn(IAND);
            this.number(Integer.numberOfTrailingZeros(CellMaker.this.grid.cellWidth()));
            this.to.visitInsn(ISHR);
            this.to.visitInsn(IADD);
        }

        private void z() {
            this.to.visitVarInsn(ILOAD, 4);
            this.to.visitVarInsn(ILOAD, this.q);
            this.number(CellMaker.this.grid.cellWidth() - 1);
            this.to.visitInsn(IAND);
            this.to.visitInsn(IADD);
        }

        @Override
        void position(final Node node) {
            switch (node.op) {
                case X -> this.x();
                case Z -> this.z();
                default -> {
                    this.to.visitVarInsn(ILOAD, 3);
                    this.number(CellMaker.this.grid.cellHeight() - 1);
                    this.to.visitInsn(IADD);
                    this.to.visitVarInsn(ILOAD, this.q);
                    this.number(Integer.numberOfTrailingZeros(this.layer));
                    this.to.visitInsn(ISHR);
                    this.to.visitInsn(ISUB);
                }
            }
        }
    }

    /** With this, x and z on the stack: the value of a flat cache. */
    private void flat(final Code code, final Node node) {
        code.to.visitMethodInsn(INVOKEVIRTUAL, Maker.FILLER, "row", "(II)[D", false);
        code.number(this.maker.row(this.maker.program.flats.get((int) node.a)));
        code.to.visitInsn(DALOAD);
    }

    /** double name(c, dy, dx, dz, x, y, z): one block. */
    private void block(final String name, final Node node) {
        final MethodVisitor to = this.maker.method(ACC_FINAL, name, "(IDDDIII)D");
        final Code code = new Code(this.maker, to, 11) {
            @Override
            boolean leaf(final Node node) {
                return node.op == Node.Op.CORNER_VALUE || node.op == Node.Op.FLAT_VALUE;
            }

            @Override
            void load(final Node node) {
                to.visitVarInsn(ALOAD, 0);
                if (node.op == Node.Op.FLAT_VALUE) {
                    to.visitVarInsn(ILOAD, 8);
                    to.visitVarInsn(ILOAD, 10);
                    CellMaker.this.flat(this, node);
                } else {
                    this.number((int) node.a);
                    to.visitVarInsn(ILOAD, 1);
                    to.visitVarInsn(DLOAD, 2);
                    to.visitVarInsn(DLOAD, 4);
                    to.visitVarInsn(DLOAD, 6);
                    to.visitMethodInsn(INVOKEVIRTUAL, Maker.FILLER, "between", "(IIDDD)D", false);
                }
            }

            @Override
            void position(final Node node) {
                to.visitVarInsn(ILOAD, node.op == Node.Op.X ? 8 : node.op == Node.Op.Y ? 9 : 10);
            }
        };
        code.expression(node);
        to.visitInsn(DRETURN);
        Maker.end(to);
    }
}
