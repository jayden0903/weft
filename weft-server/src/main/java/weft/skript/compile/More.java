package weft.skript.compile;

import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** The smaller parts of scripts that {@link Writer} writes as calls of {@link Values}: who hit whom, distances, health and so on. */
final class More implements Opcodes {

    /** Where the code goes. */
    interface Site {
        MethodVisitor to();

        /** Leaves one value or null. */
        void value(Object expression);

        void constant(Object value, String type);

        /** A variable of the method that nobody uses yet. */
        int free();

        void event();

        /** The expression's own way. */
        void ask(Object expression);
    }

    private static final String VALUES = "weft/skript/compile/Values";
    private static final String OBJECT = "Ljava/lang/Object;";
    private static final String EVENT = "Lorg/bukkit/event/Event;";
    private static final String OPERATION = "org/skriptlang/skript/lang/arithmetic/Operation";

    private More() {
    }

    /** Whether {@link #value} or {@link #truth} will write something for it. */
    static boolean knows(final Writer writer, final Object part) {
        return switch (writer.simpleName(part)) {
            case "ExprAttacker", "ExprAttacked", "ExprFinalDamage", "ExprDamage", "CondCancelled" -> true;
            case "ExprHealth" -> writer.isOne(Tree.get(part, "expr"));
            case "ExprWorld" -> writer.isOne(Tree.get(part, "expr")) && (Integer) Tree.call(part, "getTime") == 0;
            case "ExprBlock" -> writer.simpleName(Tree.get(part, "expr")).equals("EventValueExpression");
            case "ExprDistance" -> writer.isOne(Tree.get(part, "loc1")) && writer.isOne(Tree.get(part, "loc2")) && Pure.is(part, writer.skript);
            case "ExprDifference" -> Tree.get(part, "differenceInfo") != null && writer.isOne(Tree.get(part, "first")) && writer.isOne(Tree.get(part, "second"));
            case "CondChance" -> writer.isOne(Tree.get(part, "chance"));
            // skript.a.b is also there with skript.a.*
            case "CondPermission" -> writer.isOne(Tree.get(part, "senders")) && permission(writer, part) != null && !permission(writer, part).startsWith("skript.");
            default -> false;
        };
    }

    /** The permission that is asked for if there is only one, always the same. */
    private static String permission(final Writer writer, final Object condition) {
        final Object permissions = Tree.get(condition, "permissions");
        return switch (writer.simpleName(permissions)) {
            case "LiteralString", "VariableString" -> Tree.is(permissions, "isSimple") ? (String) Tree.get(permissions, "simple") : null;
            default -> null;
        };
    }

    /** Writes what leaves the value of an expression that gives one or none. False if it is not known here. */
    static boolean value(final Writer writer, final Object expression, final Site site) {
        if (!knows(writer, expression)) {
            return false;
        }
        switch (writer.simpleName(expression)) {
            case "ExprAttacker" -> {
                site.event();
                call(site, "attacker", "(" + EVENT + ")" + OBJECT);
            }
            case "ExprAttacked" -> {
                site.event();
                call(site, "attacked", "(" + EVENT + ")" + OBJECT);
                site.constant(Tree.get(expression, "type"), "ch/njol/skript/entity/EntityData");
                site.to().visitMethodInsn(INVOKESTATIC, "ch/njol/skript/lang/Trigger", "weft$entity", "(" + OBJECT + "Lch/njol/skript/entity/EntityData;)" + OBJECT, false);
            }
            case "ExprFinalDamage" -> {
                site.event();
                call(site, "finalDamage", "(" + EVENT + ")" + OBJECT);
            }
            case "ExprDamage" -> {
                site.event();
                call(site, "damage", "(" + EVENT + ")" + OBJECT);
            }
            case "ExprHealth" -> {
                site.value(Tree.get(expression, "expr"));
                call(site, "health", "(" + OBJECT + ")" + OBJECT);
            }
            case "ExprWorld" -> {
                site.value(Tree.get(expression, "expr"));
                call(site, "world", "(" + OBJECT + ")" + OBJECT);
            }
            case "ExprBlock" -> site.value(Tree.get(expression, "expr"));
            case "ExprDistance" -> {
                final Label done = new Label();
                site.value(Tree.get(expression, "loc1"));
                site.value(Tree.get(expression, "loc2"));
                call(site, "distance", "(" + OBJECT + OBJECT + ")" + OBJECT);
                site.to().visitInsn(DUP);
                site.to().visitFieldInsn(GETSTATIC, "weft/skript/compile/Code", "OTHER", OBJECT);
                site.to().visitJumpInsn(IF_ACMPNE, done);
                // in two worlds: Skript has a message for it
                site.to().visitInsn(POP);
                site.ask(expression);
                site.to().visitLabel(done);
            }
            case "ExprDifference" -> {
                final int one = site.free();
                final int other = site.free();
                final Label none = new Label();
                final Label done = new Label();
                site.value(Tree.get(expression, "first"));
                site.to().visitVarInsn(ASTORE, one);
                site.value(Tree.get(expression, "second"));
                site.to().visitVarInsn(ASTORE, other);
                site.to().visitVarInsn(ALOAD, one);
                site.to().visitJumpInsn(IFNULL, none);
                site.to().visitVarInsn(ALOAD, other);
                site.to().visitJumpInsn(IFNULL, none);
                site.constant(Tree.call(Tree.get(expression, "differenceInfo"), "operation"), OPERATION);
                site.to().visitVarInsn(ALOAD, one);
                site.to().visitVarInsn(ALOAD, other);
                site.to().visitMethodInsn(INVOKEINTERFACE, OPERATION, "calculate", "(" + OBJECT + OBJECT + ")" + OBJECT, true);
                site.to().visitJumpInsn(GOTO, done);
                site.to().visitLabel(none);
                site.to().visitInsn(ACONST_NULL);
                site.to().visitLabel(done);
            }
            default -> throw new IllegalStateException(expression.toString());
        }
        return true;
    }

    /** Writes what leaves 1 or 0 for a condition that is known here. */
    static void truth(final Writer writer, final Object condition, final Site site) {
        final boolean negated;
        switch (writer.simpleName(condition)) {
            case "CondCancelled" -> {
                negated = Tree.is(condition, "negated");
                site.event();
                call(site, "cancelled", "(" + EVENT + ")Z");
            }
            case "CondChance" -> {
                negated = false;
                site.value(Tree.get(condition, "chance"));
                site.to().visitInsn(Tree.is(condition, "percent") ? ICONST_1 : ICONST_0);
                site.to().visitInsn(Tree.is(condition, "negated") ? ICONST_1 : ICONST_0);
                call(site, "chance", "(" + OBJECT + "ZZ)Z");
            }
            case "CondPermission" -> {
                negated = Tree.is(condition, "negated");
                site.value(Tree.get(condition, "senders"));
                site.to().visitLdcInsn(permission(writer, condition));
                call(site, "permitted", "(" + OBJECT + "Ljava/lang/String;)Z");
            }
            default -> throw new IllegalStateException(condition.toString());
        }
        if (negated) {
            site.to().visitInsn(ICONST_1);
            site.to().visitInsn(IXOR);
        }
    }

    private static void call(final Site site, final String name, final String descriptor) {
        site.to().visitMethodInsn(INVOKESTATIC, VALUES, name, descriptor, false);
    }
}
