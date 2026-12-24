package weft.skript.compile;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.util.Vector;
import weft.skript.Name;
import weft.skript.Names;

/** Makes the {@link Lines} that {@link Sight} walks out of Skript's tree. What is not known here ends the look when it is come to. */
final class Parts {

    private final Writer writer;
    private final ClassLoader skript;
    /** The loop whose value is the player, null if it is the player of the event. */
    private final Object subjectLoop;
    private final Map<Object, Lines[]> functions;
    private final Map<String, Integer> locals = new LinkedHashMap<>();
    private final Map<Object, Lines.Line> lines = new IdentityHashMap<>();
    private final Map<Object, Integer> loops = new IdentityHashMap<>();
    /** Those that go over what the player carries. */
    private final Set<Object> itemLoops = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    private boolean items;
    private final Set<String> written = new java.util.HashSet<>();

    private Parts(final Writer writer, final Object subjectLoop, final Map<Object, Lines[]> functions) {
        this.writer = writer;
        this.skript = writer.skript;
        this.subjectLoop = subjectLoop;
        this.functions = functions;
    }

    /** A whole trigger. */
    static Lines trigger(final Writer writer) {
        return new Parts(writer, null, new IdentityHashMap<>()).from(Tree.get(writer.trigger, "first"), null, List.of());
    }

    /** The body of a loop over players. */
    static Lines body(final Writer writer, final Object loop) {
        return new Parts(writer, loop, new IdentityHashMap<>()).from(Tree.get(loop, "first"), loop, List.of());
    }

    private Lines from(final Object first, final Object last, final List<String> parameters) {
        final Lines.Line start = this.line(first);
        final Lines.Line end = last == null ? null : this.line(last);
        final int[] places = new int[parameters.size()];
        for (int i = 0; i < places.length; ++i) {
            places[i] = this.locals.getOrDefault(parameters.get(i), -1);
        }
        return new Lines(start, end, this.locals.size(), places, this.loops.size(), !this.functions.isEmpty(), this.items, this.written);
    }

    // --- lines

    private Lines.Line line(final Object first) {
        if (first == null) {
            return null;
        }
        final Lines.Line known = this.lines.get(first);
        if (known != null) {
            return known;
        }
        // one after the other: a trigger can be longer than the stack of the thread
        final List<Lines.Line> todo = new ArrayList<>();
        final Lines.Line start = this.fresh(first, todo);
        while (!todo.isEmpty()) {
            this.fill(todo.removeLast(), todo);
        }
        return start;
    }

    private Lines.Line fresh(final Object item, final List<Lines.Line> todo) {
        if (item == null) {
            return null;
        }
        Lines.Line line = this.lines.get(item);
        if (line == null) {
            line = new Lines.Line(item);
            this.lines.put(item, line);
            todo.add(line);
        }
        return line;
    }

    private void fill(final Lines.Line line, final List<Lines.Line> todo) {
        final Object item = line.item;
        final Writer.Step step = this.writer.steps.get(item);
        if (item == this.subjectLoop || step == null) {
            return;
        }
        final String name = this.writer.simpleName(item);
        switch (step.kind()) {
            case GO -> line.kind = Lines.Kind.GO;
            case NEXT -> {
                if (name.equals("EffChange")) {
                    line.part = this.change(item);
                    line.kind = line.part == null ? Lines.Kind.STOP : Lines.Kind.EFFECT;
                }
            }
            case CHECK -> {
                line.part = this.condition(item);
                line.kind = Lines.Kind.IF;
            }
            case IF -> {
                line.part = this.condition(Tree.get(item, "conditional"));
                line.kind = Lines.Kind.IF;
            }
            case LOOP -> {
                final Object expression = Tree.get(item, "expression");
                final String over = this.simple(expression);
                if (over.equals("ch.njol.skript.lang.Variable") && !Tree.is(expression, "local") && Tree.is(expression, "list") && !this.usesLocals(expression)) {
                    line.title = this.title(expression);
                    line.kind = line.title == null ? Lines.Kind.STOP : Lines.Kind.LIST;
                } else if (over.equals("ch.njol.skript.expressions.ExprTimes") && this.simple(Tree.get(expression, "end")).endsWith("Literal")) {
                    line.kind = Lines.Kind.TIMES;
                } else if (over.equals("ch.njol.skript.expressions.ExprItemsIn") && Tree.get(expression, "types") == null && this.isOwnInventory(Tree.get(expression, "inventories"))) {
                    line.kind = Lines.Kind.ITEMS;
                    this.itemLoops.add(item);
                    this.items = true;
                }
                line.at = this.loops.computeIfAbsent(item, i -> this.loops.size());
            }
            case EXIT -> {
                line.ends = (List<?>) Tree.get(item, "sectionsToExit");
                line.kind = Lines.Kind.EXIT;
            }
            case RETURN -> {
                line.part = this.value(Tree.get(item, "value"));
                line.kind = Lines.Kind.RETURN;
            }
            default -> {
            }
        }
        if (line.kind == Lines.Kind.STOP) {
            return;
        }
        line.then = this.fresh(step.then(), todo);
        line.otherwise = this.fresh(step.otherwise(), todo);
    }

    private boolean usesLocals(final Object part) {
        final Elements.Uses uses = this.writer.elements.of(part);
        return uses.all || !uses.names.isEmpty() || !uses.firsts.isEmpty();
    }

    private Part change(final Object item) {
        final Object changed = Tree.get(item, "changed");
        final Object changer = Tree.get(item, "changer");
        final String mode = Tree.get(item, "mode").toString();
        if (!this.simple(changed).equals("ch.njol.skript.lang.Variable") || Tree.is(changed, "list") || changer != null && !this.writer.isOne(changer)) {
            return null;
        }
        final boolean adds = mode.equals("ADD") || mode.equals("REMOVE");
        if (!adds && !mode.equals("SET") && !mode.equals("DELETE") || changer == null != mode.equals("DELETE")) {
            return null;
        }
        final Object operator = adds ? Writer.operator(this.skript, mode.equals("ADD") ? "ADDITION" : "SUBTRACTION") : null;
        if (Tree.is(changed, "local")) {
            final Part.Local local = this.local(changed);
            if (local != null) {
                this.locals.forEach((name, at) -> {
                    if (at == local.at) {
                        this.written.add(name);
                    }
                });
            }
            return local == null ? null : new Part.Change(local, null, changer == null ? null : this.value(changer), mode, operator);
        }
        if (adds) {
            return null;
        }
        final Part.Title title = this.title(changed);
        return title == null ? null : new Part.Change(null, title, changer == null ? null : this.value(changer), mode, null);
    }

    // --- values

    /** The full name of a class of Skript, else "". */
    private String simple(final Object of) {
        return of == null || of.getClass().getClassLoader() != this.skript ? "" : of.getClass().getName();
    }

    private Part.Local local(final Object variable) {
        final Object text = Tree.get(variable, "name");
        if (Tree.is(variable, "list") || !Tree.is(text, "isSimple")) {
            return null;
        }
        String name = (String) Tree.get(text, "simple");
        if (this.writer.insensitive) {
            name = name.toLowerCase(java.util.Locale.ENGLISH);
        }
        if (name.contains("::") || name.contains("*")) {
            return null;
        }
        return new Part.Local(this.locals.computeIfAbsent(name, n -> this.locals.size()), (Class<?>[]) Tree.get(variable, "types"));
    }

    private Part.Title title(final Object variable) {
        final Object text = Tree.get(variable, "name");
        final Names names = (Names) Tree.call(text, "weft$names", this.writer.insensitive);
        if (names.only != null) {
            return new Part.Title(names.only, null, null, null, this.writer.insensitive);
        }
        if (names.value >= 0) {
            final Object part = ((Object[]) Tree.get(text, "strings"))[names.value];
            return this.writer.isOne(part) ? new Part.Title(null, text, this.value(part), null, this.writer.insensitive) : null;
        }
        final Part whole = this.join(text);
        return whole == null ? null : new Part.Title(null, null, null, whole, this.writer.insensitive);
    }

    private Part join(final Object text) {
        final Object[] strings = (Object[]) Tree.get(text, "strings");
        final Object[] parts = new Object[strings.length];
        for (int i = 0; i < strings.length; ++i) {
            if (Tree.implementsInterface(strings[i].getClass(), "ch.njol.skript.lang.Expression")) {
                if (!this.writer.isOne(strings[i])) {
                    return null;
                }
                parts[i] = this.value(strings[i]);
            } else {
                parts[i] = String.valueOf(strings[i]);
            }
        }
        return new Part.Join(parts, Tree.get(text, "mode"));
    }

    private Part value(final Object expression) {
        final Part found = this.known(expression);
        return found == null ? Part.UNKNOWN : found;
    }

    private Part known(final Object expression) {
        final String type = this.simple(expression);
        switch (type.substring(type.lastIndexOf('.') + 1)) {
            case "Variable" -> {
                if (Tree.is(expression, "list")) {
                    return null;
                }
                if (Tree.is(expression, "local")) {
                    return this.local(expression);
                }
                final Part.Title title = this.title(expression);
                return title == null ? null : new Part.Global(title, (Class<?>[]) Tree.get(expression, "types"));
            }
            case "VariableString", "LiteralString" -> {
                return Tree.is(expression, "isSimple") ? new Part.Constant(Tree.get(expression, "simple")) : this.join(expression);
            }
            case "SimpleLiteral", "ConvertedLiteral", "SimplifiedLiteral" -> {
                final Object literal = Writer.literal(expression);
                return literal == null ? null : new Part.Constant(literal);
            }
            case "ConvertedExpression", "ConvertedKeyProviderExpression" -> {
                // from the player to its place; everything else is left to Skript
                return Tree.call(expression, "getReturnType") == org.bukkit.Location.class ? new Part.Place(this.value(Tree.get(expression, "source"))) : null;
            }
            case "ExprLocationOf" -> {
                return new Part.Place(this.value(Tree.get(expression, "expr")));
            }
            case "ExprEventExpression" -> {
                return this.value(Tree.get(expression, "expr"));
            }
            case "ExprEntity" -> {
                return this.subjectLoop == null && this.simple(Tree.get(expression, "entity")).endsWith(".EventValueExpression")
                    && Tree.call(Tree.get(expression, "entity"), "getReturnType") == org.bukkit.entity.Player.class && this.isPlayer(Tree.get(expression, "type")) ? new Part.Subject() : null;
            }
            case "ExprLoopValue" -> {
                final Object loop = Tree.get(expression, "loop");
                final String state = Tree.get(expression, "selectedState").toString();
                if (loop == this.subjectLoop) {
                    return state.equals("CURRENT") && !Tree.is(expression, "isKeyedLoop") ? new Part.Subject() : null;
                }
                final Integer at = this.loops.get(loop);
                return state.equals("NEXT") || at == null ? null : new Part.Looped(at, state.equals("PREVIOUS"), Tree.is(expression, "isKeyedLoop"), Tree.is(expression, "isIndex"));
            }
            case "PropExprWXYZ" -> {
                final int probe = switch (Tree.get(expression, "axis").toString().toUpperCase(java.util.Locale.ENGLISH)) {
                    case "X" -> Moving.X;
                    case "Y" -> Moving.Y;
                    case "Z" -> Moving.Z;
                    default -> -1;
                };
                return probe < 0 ? null : new Part.Coordinate(new Part.Place(this.value(Tree.get(expression, "expr"))), probe);
            }
            case "ExprYawPitch" -> {
                return new Part.Coordinate(this.value(Tree.get(expression, "expr")), Tree.is(expression, "usesYaw") ? Moving.YAW : Moving.PITCH);
            }
            case "ExprUUID" -> {
                return new Part.Id(this.value(Tree.get(expression, "expr")));
            }
            case "ExprWorld" -> {
                return this.writer.isOne(Tree.get(expression, "expr")) ? new Part.WorldOf(this.value(Tree.get(expression, "expr"))) : null;
            }
            case "ExprDistance" -> {
                return new Part.Distance(this.value(Tree.get(expression, "loc1")), this.value(Tree.get(expression, "loc2")));
            }
            case "ExprBlock" -> {
                return this.block(Tree.get(expression, "expr"));
            }
            case "ExprDefaultValue" -> {
                return this.writer.isOne(expression) ? new Part.Default(this.value(Tree.get(expression, "values")), this.value(Tree.get(expression, "defaultValues"))) : null;
            }
            case "ExprTernary" -> {
                return this.writer.isOne(expression) ? new Part.Choice(this.condition(Tree.get(expression, "condition")), this.value(Tree.get(expression, "ifTrue")), this.value(Tree.get(expression, "ifFalse"))) : null;
            }
            case "ExprArithmetic" -> {
                return this.calculation(Tree.get(expression, "arithmeticGettable"));
            }
            case "ExprFunctionCall" -> {
                return this.call(Tree.get(expression, "reference"), (Class<?>[]) Tree.get(expression, "returnTypes"));
            }
            default -> {
                return null;
            }
        }
    }

    private boolean isPlayer(final Object data) {
        return Tree.call(data, "getType") == org.bukkit.entity.Player.class && this.simple(data).equals("ch.njol.skript.entity.SimpleEntityData");
    }

    /** "block under player": a fixed way from the place of the player. */
    private Part block(final Object converted) {
        if (!this.simple(converted).equals("ch.njol.skript.lang.util.ConvertedExpression")) {
            return null;
        }
        final Object source = Tree.get(converted, "source");
        if (!this.simple(source).equals("ch.njol.skript.util.Direction$1")) {
            return null;
        }
        final Object way = Tree.get(source, "val$dirs");
        final Part place = new Part.Place(this.value(Tree.get(source, "val$locs")));
        final String type = this.simple(way);
        if (type.equals("ch.njol.skript.literals.LitAt")) {
            return new Part.BlockNear(place, 0.0, 0.0, 0.0);
        }
        if (type.equals("ch.njol.skript.expressions.ExprDirection") && Tree.get(way, "direction") instanceof final Vector direction && Tree.get(way, "next") == null) {
            final Object amount = Tree.get(way, "amount");
            final Object literal = amount == null ? null : this.simple(amount).endsWith("Literal") ? Writer.literal(amount) : null;
            if (amount != null && !(literal instanceof Number)) {
                return null;
            }
            final double length = amount == null ? 1 : ((Number) literal).doubleValue();
            return new Part.BlockNear(place, direction.getX() * length, direction.getY() * length, direction.getZ() * length);
        }
        return null;
    }

    private Part calculation(final Object part) {
        if (!this.simple(part).equals("ch.njol.skript.expressions.arithmetic.ArithmeticChain")) {
            final Object expression = Tree.get(part, "expression");
            return this.writer.isOne(expression) ? new Part.Operand(this.value(expression), (Class<?>) Tree.call(expression, "getReturnType")) : Part.UNKNOWN;
        }
        final Object left = Tree.get(part, "left");
        final Object operator = Tree.get(part, "operator");
        String name = "";
        for (final String one : List.of("ADDITION", "SUBTRACTION", "MULTIPLICATION", "DIVISION")) {
            if (Writer.operator(this.skript, one) == operator && this.isPlain(operator, part)) {
                name = one;
            }
        }
        return new Part.Calculation(part, this.calculation(left), this.calculation(Tree.get(part, "right")), left.getClass() == part.getClass(), name);
    }

    /** Whether two numbers are calculated by what Skript itself has for them. */
    private boolean isPlain(final Object operator, final Object chain) {
        try {
            final Class<?> arithmetics = Class.forName("org.skriptlang.skript.lang.arithmetic.Arithmetics", true, this.skript);
            final java.lang.reflect.Method find = arithmetics.getMethod("getOperationInfo", operator.getClass(), Class.class, Class.class);
            final Object info = find.invoke(null, operator, Double.class, Double.class);
            final Object own = Tree.get(chain, "operationInfo");
            final Object operation = info == null ? null : Tree.call(info, "operation");
            return operation != null && operation.getClass().getName().startsWith("ch.njol.skript.classes.data.DefaultOperations$")
                && (own == null || Tree.call(own, "operation") == operation);
        } catch (final ReflectiveOperationException e) {
            return false;
        }
    }

    private Part call(final Object reference, final Class<?>[] types) {
        if (!this.simple(reference).equals("org.skriptlang.skript.common.function.FunctionReference")) {
            return null;
        }
        final Object function = Tree.get(reference, "cachedFunction");
        final Map<?, ?> arguments = (Map<?, ?>) Tree.get(reference, "cachedArguments");
        if (function == null || arguments == null || function.getClass().getClassLoader() != this.skript) {
            return null;
        }
        final Object[] wanted = Writer.parameters(function);
        final Part[] given = new Part[wanted.length];
        final List<String> names = new ArrayList<>();
        int found = 0;
        for (int i = 0; i < wanted.length; ++i) {
            if (!Writer.plain(wanted[i])) {
                return null;
            }
            final String name = (String) Tree.call(wanted[i], "name");
            names.add(this.writer.insensitive ? name.toLowerCase(java.util.Locale.ENGLISH) : name);
            final Object argument = arguments.get(name);
            if (argument != null) {
                ++found;
                final Object expression = Tree.get(argument, "expression");
                if (!this.writer.isOne(expression)) {
                    return null;
                }
                given[i] = this.value(expression);
            }
        }
        if (found != arguments.size()) {
            return null;
        }
        final String type = this.simple(function);
        final String name = (String) Tree.call(function, "getName");
        if (type.equals("org.skriptlang.skript.common.function.DefaultFunctionImpl") && name.equals("floor") && given.length == 1 && found == 1) {
            return new Part.Floor(given[0]);
        }
        if (type.startsWith("ch.njol.skript.classes.data.DefaultFunctions$") && Tree.extendsClass(function.getClass(), "ch.njol.skript.lang.function.SimpleJavaFunction") && PLAIN.contains(name)
            && given.length <= 2) {
            for (int i = 0; i < given.length; ++i) {
                if (given[i] == null) {
                    final Object otherwise = Writer.byDefault(this.writer, wanted[i]);
                    if (otherwise == null) {
                        return null;
                    }
                    given[i] = new Part.Constant(otherwise);
                }
            }
            return new Part.Simple(function, given.length, given[0], given.length > 1 ? given[1] : null, name.equals("mod"));
        }
        if (!type.equals("ch.njol.skript.lang.function.ScriptFunction") || Tree.call(function, "getReturnType") != null && !(Boolean) Tree.call(function, "isSingle")) {
            return null;
        }
        for (final Part one : given) {
            if (one == null) {
                // a value of its own for what is not given
                return null;
            }
        }
        if (Compiler.hasDefaults(Tree.get(function, "trigger"))) {
            // its script says what variables are when they are not set, no matter what the script of this trigger says
            return null;
        }
        Lines[] lines = this.functions.get(function);
        if (lines == null) {
            lines = new Lines[1];
            this.functions.put(function, lines);
            final Writer inner = new Writer(Tree.get(function, "trigger"), this.writer.insensitive);
            lines[0] = new Parts(inner, NOBODY, this.functions).from(Tree.get(inner.trigger, "first"), null, names);
        }
        return new Part.Call(reference, function, given, lines, types);
    }

    /** In a function there is no player of an event. */
    private static final Object NOBODY = new Object();

    private static final Set<String> PLAIN = Set.of("round", "ceil", "ceiling", "abs", "mod", "exp", "ln", "log", "sqrt", "sin", "cos", "tan", "asin", "acos", "atan", "atan2");

    // --- conditions

    private Part condition(final Object condition) {
        final long slots = this.slotsOfCondition(condition);
        if (slots > 0L) {
            this.items = true;
            return new Part.Items(condition, slots);
        }
        final Part found = this.knownCondition(condition);
        return found == null ? Part.UNKNOWN : found;
    }

    // --- conditions on the items of the player: which slots they depend on, 0 if on something else as well

    private boolean isOwnInventory(final Object expression) {
        return this.simple(expression).equals("ch.njol.skript.expressions.ExprInventory") && this.isSubject(Tree.get(expression, "holders"));
    }

    /** The player that it is all about. */
    private boolean isSubject(final Object expression) {
        return this.known(expression) instanceof Part.Subject;
    }

    private long slotsOfCondition(final Object condition) {
        return switch (this.simple(condition)) {
            case "org.skriptlang.skript.common.properties.conditions.PropCondContains" -> ItemTest.isConstant(this.writer, Tree.get(condition, "needles")) ? this.slotsOf(Tree.get(condition, "haystack")) : 0L;
            case "ch.njol.skript.conditions.CondIsSet" -> this.slotsOf(Tree.get(condition, "expr"));
            case "ch.njol.skript.conditions.CondCompare" -> Tree.get(condition, "third") == null && ItemTest.isPlainItem(this.writer, Tree.get(condition, "second")) ? this.slotsOf(Tree.get(condition, "first")) : 0L;
            default -> 0L;
        };
    }

    private long slotsOf(final Object expression) {
        return switch (this.simple(expression)) {
            case "org.skriptlang.skript.common.properties.expressions.PropExprName" -> this.slotsOf(Tree.get(expression, "expr"));
            case "ch.njol.skript.expressions.ExprLore" -> Tree.get(expression, "lineNumber") == null || ItemTest.isConstant(this.writer, Tree.get(expression, "lineNumber")) ? this.slotsOf(Tree.get(expression, "item")) : 0L;
            case "ch.njol.skript.lang.util.ConvertedExpression" -> this.slotsOf(Tree.get(expression, "source"));
            case "ch.njol.skript.expressions.ExprLoopValue" -> this.itemLoops.contains(Tree.get(expression, "loop")) && Tree.get(expression, "selectedState").toString().equals("CURRENT")
                && !Tree.is(expression, "isKeyedLoop") ? Carried.ALL : 0L;
            case "ch.njol.skript.expressions.ExprArmorSlot" -> this.isSubject(Tree.get(expression, "expr")) && Tree.get(expression, "slots") != null ? ItemTest.worn(this.writer, Tree.get(expression, "slots")) : 0L;
            default -> 0L;
        };
    }

    private Part knownCondition(final Object condition) {
        final String type = this.simple(condition);
        switch (type.substring(type.lastIndexOf('.') + 1)) {
            case "CompoundConditional" -> {
                final String operator = Tree.get(condition, "operator").toString();
                final Object[] all = ((java.util.Collection<?>) Tree.get(condition, "componentConditionals")).toArray();
                if (all.length == 1 && !operator.equals("NOT")) {
                    return this.condition(all[0]);
                }
                if (!operator.equals("AND") && !operator.equals("OR")) {
                    return null;
                }
                final Part[] parts = new Part[all.length];
                for (int i = 0; i < parts.length; ++i) {
                    parts[i] = this.condition(all[i]);
                }
                return new Part.All(parts, operator.equals("AND"));
            }
            case "CondIsSet" -> {
                final Object expression = Tree.get(condition, "expr");
                return this.writer.isOne(expression) ? new Part.IsSet(this.value(expression), Tree.is(condition, "negated")) : null;
            }
            case "CondIsOnGround" -> {
                return this.flag(condition, Note.GROUND);
            }
            case "CondIsSneaking" -> {
                return this.flag(condition, Note.SNEAKS);
            }
            case "CondIsSprinting" -> {
                return this.flag(condition, Note.SPRINTS);
            }
            case "CondCompare" -> {
                final Object first = Tree.get(condition, "first");
                final Object second = Tree.get(condition, "second");
                final Object third = Tree.get(condition, "third");
                if (!this.writer.isOne(first) || !this.writer.isOne(second) || third != null && !this.writer.isOne(third)) {
                    return null;
                }
                final Object relation = Tree.get(condition, "relation");
                return new Part.Compare(this.value(first), this.value(second), third == null ? null : this.value(third), relation, relation(relation, "GREATER_OR_EQUAL"), relation(relation, "SMALLER_OR_EQUAL"),
                    ((Enum<?>) relation).name().equals("NOT_EQUAL"), Tree.get(condition, "comparator"), Tree.is(condition, "negated"));
            }
            default -> {
                return null;
            }
        }
    }

    private Part flag(final Object condition, final int flag) {
        final Object expression = Tree.get(condition, "expr");
        return this.writer.isOne(expression) ? new Part.Flag(condition, this.value(expression), flag, Tree.is(condition, "negated")) : null;
    }

    private static Object relation(final Object one, final String name) {
        for (final Object relation : one.getClass().getEnumConstants()) {
            if (((Enum<?>) relation).name().equals(name)) {
                return relation;
            }
        }
        throw new IllegalStateException(name);
    }

    /** Names of the local variables that these lines read or write. */
    Set<String> names() {
        return new LinkedHashSet<>(this.locals.keySet());
    }
}
