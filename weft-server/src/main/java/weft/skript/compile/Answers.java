package weft.skript.compile;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import weft.skript.Immutable;

/**
 * What a function of a script gave before, by its arguments. Scripts write numbers and bars with such functions, for every
 * player several times a second, and most of the time with the same few numbers.
 *
 * <p>Only for a function that looks at nothing but its arguments: no global variable, no player, no time, no chance, and of
 * other functions only those of Skript that calculate. Only for arguments and answers that nobody can change.</p>
 *
 * <p>Belongs to the code of the function and goes with it. Server thread only.</p>
 */
public final class Answers {

    private static final Set<String> CALCULATE = Set.of("floor", "round", "ceil", "ceiling", "abs", "mod", "exp", "ln", "log", "sqrt", "sin", "cos", "tan", "asin", "acos",
        "atan", "atan2", "sum", "product", "max", "min");
    private static final int ROWS = 512;
    /** Longer texts are not worth the room. */
    private static final int LONGEST = 256;
    /** After so many calls it is looked at whether remembering pays. */
    private static final int ROUND = 2048;
    /** So many calls are left alone if it does not. */
    private static final int REST = 1 << 17;

    /** The calls of Skript's functions in it, and the functions they were for when the code was made. */
    public final Object[] references;
    public final Object[] functions;

    private final int width;
    private Object[] table;
    private int accuracy;
    private boolean sensitive;
    private int asked;
    private int found;
    private int rest;

    /** Where the answer to the last question goes, below zero for nowhere. */
    private int at;

    private Answers(final int parameters, final List<Object> references) {
        this.width = parameters + 1;
        this.references = references.toArray();
        this.functions = references.stream().map(reference -> Tree.get(reference, "cachedFunction")).toArray();
    }

    // --- the server thread

    /**
     * The answer from before, or null.
     *
     * @param accuracy  how many digits numbers have in texts
     * @param sensitive whether the case of texts matters
     */
    public Object get(final Object first, final Object second, final Object third, final Object fourth, final int accuracy, final boolean sensitive) {
        this.at = -1;
        if (this.rest > 0) {
            --this.rest;
            return null;
        }
        if (++this.asked == ROUND) {
            if (this.found < ROUND / 4) {
                this.rest = REST;
                this.table = null;
            }
            this.asked = this.found = 0;
        }
        if (this.table == null || this.accuracy != accuracy || this.sensitive != sensitive) {
            this.table = new Object[ROWS * this.width];
            this.accuracy = accuracy;
            this.sensitive = sensitive;
        }
        if (!fits(first) || !fits(second) || !fits(third) || !fits(fourth)) {
            return null;
        }
        int hash = hash(first);
        hash = hash * 31 + hash(second);
        hash = hash * 31 + hash(third);
        hash = hash * 31 + hash(fourth);
        final int row = (hash * 0x9E3779B9 >>> 32 - 9) * this.width;
        this.at = row;
        final Object[] table = this.table;
        final Object answer = table[row];
        if (answer == null) {
            return null;
        }
        final int width = this.width;
        if (width > 1 && !same(table[row + 1], first) || width > 2 && !same(table[row + 2], second) || width > 3 && !same(table[row + 3], third) || width > 4 && !same(table[row + 4], fourth)) {
            return null;
        }
        ++this.found;
        return answer;
    }

    /** What {@link #get} should have given. Nothing is kept if the function failed, or gave nothing. */
    public void keep(final int at, final Object first, final Object second, final Object third, final Object fourth, final Object answer) {
        final Object[] table = this.table;
        if (at < 0 || table == null || answer == null || !fits(answer)) {
            return;
        }
        final int width = this.width;
        if (width > 1) table[at + 1] = first;
        if (width > 2) table[at + 2] = second;
        if (width > 3) table[at + 3] = third;
        if (width > 4) table[at + 4] = fourth;
        table[at] = answer;
    }

    public int at() {
        return this.at;
    }

    private static boolean fits(final Object value) {
        return value == null || value instanceof Long || value instanceof Double || (value instanceof final String text ? text.length() <= LONGEST : Immutable.is(value.getClass()));
    }

    private static int hash(final Object value) {
        return value == null ? 0 : value.hashCode();
    }

    private static boolean same(final Object one, final Object other) {
        // equals of these classes asks for the same class, and tells 0.0 from -0.0
        return one == other || one != null && one.equals(other);
    }

    // --- looking at the function

    /** @param lines all that the code can get to */
    static Answers of(final List<Object> lines, final int parameters, final ClassLoader skript) {
        final Look look = new Look(skript);
        for (final Object line : lines) {
            if (!look.line(line)) {
                return null;
            }
        }
        return new Answers(parameters, look.references);
    }

    private static final class Look {
        private final ClassLoader skript;
        private final List<Object> references = new ArrayList<>();
        private final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());

        Look(final ClassLoader skript) {
            this.skript = skript;
        }

        private String name(final Object of) {
            final Class<?> type = of.getClass();
            return type.getClassLoader() == this.skript && Known.is(type.getName()) ? type.getSimpleName() : "";
        }

        boolean line(final Object line) {
            return switch (this.name(line)) {
                case "SecConditional" -> Tree.is(line, "parseIf") || Tree.get(line, "conditional") == null || this.holds(Tree.get(line, "conditional"));
                case "SecLoop" -> !Tree.is(line, "iterableSingle") && this.list(Tree.get(line, "expression"));
                case "EffReturn" -> this.value(Tree.get(line, "value"));
                case "EffExit", "EffContinue" -> true;
                case "EffChange" -> {
                    final Object changed = Tree.get(line, "changed");
                    final Object changer = Tree.get(line, "changer");
                    yield this.name(changed).equals("Variable") && this.variable(changed) && (changer == null || this.list(changer));
                }
                default -> false;
            };
        }

        private boolean list(final Object expression) {
            if (this.name(expression).equals("ExprTimes")) {
                return this.value(Tree.get(expression, "end"));
            }
            return this.value(expression);
        }

        private boolean variable(final Object variable) {
            return Tree.is(variable, "local") && this.value(Tree.get(variable, "name"));
        }

        private boolean value(final Object expression) {
            return switch (this.name(expression)) {
                case "Variable" -> this.variable(expression);
                case "VariableString", "LiteralString" -> {
                    if (!Tree.is(expression, "isSimple")) {
                        for (final Object part : (Object[]) Tree.get(expression, "strings")) {
                            if (!(part instanceof String) && !(Tree.implementsInterface(part.getClass(), "ch.njol.skript.lang.Expression") && this.value(part))) {
                                yield false;
                            }
                        }
                    }
                    yield true;
                }
                case "SimpleLiteral", "ConvertedLiteral", "SimplifiedLiteral" ->
                    Arrays.stream((Object[]) Tree.call(expression, "getArray")).allMatch(value -> value != null && Immutable.is(value.getClass()));
                case "ConvertedExpression", "ConvertedKeyProviderExpression" ->
                    // a text also becomes the world of that name, if there is one just now
                    Tree.get(expression, "converter").getClass().getClassLoader() == this.skript && calculated((Class<?>) Tree.get(expression, "to")) && this.value(Tree.get(expression, "source"));
                case "ExprArithmetic" -> this.calculation(Tree.get(expression, "arithmeticGettable"));
                case "ExprDefaultValue" -> this.value(Tree.get(expression, "values")) && this.value(Tree.get(expression, "defaultValues"));
                case "ExprTernary" -> this.holds(Tree.get(expression, "condition")) && this.value(Tree.get(expression, "ifTrue")) && this.value(Tree.get(expression, "ifFalse"));
                case "ExprLoopValue" -> !Tree.get(expression, "selectedState").toString().equals("NEXT");
                case "ExprFunctionCall" -> this.call(Tree.get(expression, "reference"));
                default -> false;
            };
        }

        private static boolean calculated(final Class<?> type) {
            return type == Number.class || Immutable.is(type);
        }

        private boolean calculation(final Object part) {
            if (part.getClass().getName().equals("ch.njol.skript.expressions.arithmetic.ArithmeticExpressionInfo")) {
                return this.value(Tree.get(part, "expression"));
            }
            return part.getClass().getName().equals("ch.njol.skript.expressions.arithmetic.ArithmeticChain") && this.calculation(Tree.get(part, "left")) && this.calculation(Tree.get(part, "right"));
        }

        private boolean call(final Object reference) {
            final Object function = Tree.get(reference, "cachedFunction");
            final Object arguments = Tree.get(reference, "cachedArguments");
            if (function == null || arguments == null || function.getClass().getClassLoader() != this.skript) {
                return false;
            }
            final String type = function.getClass().getName();
            if (!type.startsWith("ch.njol.skript.classes.data.DefaultFunctions$") && !type.equals("org.skriptlang.skript.common.function.DefaultFunctionImpl")
                || !CALCULATE.contains(String.valueOf(Tree.call(function, "getName")))) {
                return false;
            }
            if (this.seen.add(reference)) {
                this.references.add(reference);
            }
            for (final Object argument : ((Map<?, ?>) arguments).values()) {
                if (!this.value(Tree.get(argument, "expression"))) {
                    return false;
                }
            }
            return true;
        }

        private boolean holds(final Object condition) {
            switch (this.name(condition)) {
                case "CompoundConditional" -> {
                    for (final Object one : ((java.util.Collection<?>) Tree.get(condition, "componentConditionals")).toArray()) {
                        if (!this.holds(one)) {
                            return false;
                        }
                    }
                    return true;
                }
                case "CondCompare" -> {
                    final Object third = Tree.get(condition, "third");
                    return this.value(Tree.get(condition, "first")) && this.value(Tree.get(condition, "second")) && (third == null || this.value(third));
                }
                case "CondIsSet" -> {
                    return this.value(Tree.get(condition, "expr"));
                }
                default -> {
                    return false;
                }
            }
        }
    }
}
