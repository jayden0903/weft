package weft.skript.compile;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import weft.Weft;
import weft.skript.Name;
import weft.skript.Names;
import weft.skript.SkriptPatches;

/**
 * Makes Java code of a trigger. The objects of Skript's tree are constants in it, so the JVM knows the class of each of them
 * and can put their methods in place.
 *
 * <p>Every line that is not known here is run by its own object as before, and so is every expression. What may leave the
 * trigger and come back later, like a wait, ends the code: the rest runs in Skript's tree. Local variables with a plain name
 * are variables of the method. Before anything of Skript that may ask for them runs, they are put where it looks.</p>
 */
final class Writer implements Opcodes {

    private static final String LANG = "ch/njol/skript/lang/";
    private static final String TRIGGER = LANG + "Trigger";
    private static final String ITEM = LANG + "TriggerItem";
    private static final String EXPRESSION = LANG + "Expression";
    private static final String LOOP = "ch/njol/skript/sections/SecLoop";
    private static final String VARIABLES = "ch/njol/skript/variables/Variables";
    private static final String CLASSES = "ch/njol/skript/registrations/Classes";
    private static final String MODE = "ch/njol/skript/util/StringMode";
    private static final String COMPARATOR = "org/skriptlang/skript/lang/comparator/Comparator";
    private static final String RELATION = "org/skriptlang/skript/lang/comparator/Relation";
    private static final String CONVERTER = "org/skriptlang/skript/lang/converter/Converter";
    private static final String ARITHMETIC = "ch/njol/skript/expressions/arithmetic/";
    private static final String EVENT_VALUE = "ch/njol/skript/expressions/base/EventValueExpression";
    private static final String PROPERTY = "org/skriptlang/skript/lang/properties/PropertyBaseExpression";
    private static final String PROPERTY_CONDITION = "ch/njol/skript/conditions/base/PropertyCondition";
    private static final String REFERENCE = "org/skriptlang/skript/common/function/FunctionReference";
    private static final String FUNCTION = LANG + "function/";
    private static final String CODE = "weft/skript/compile/Code";
    private static final String RUN = "weft/skript/compile/LoopRun";
    private static final String BLOCK_TEST = "weft/skript/compile/BlockTest";
    private static final String ITEM_TEST = "weft/skript/compile/ItemTest";
    private static final String SIDEBAR = "weft/skript/compile/Sidebar";
    private static final String STILL = "weft/skript/compile/Still";
    private static final String NAME = "weft/skript/Name";
    private static final String EVENT = "org/bukkit/event/Event";
    private static final String OBJECT = "java/lang/Object";
    private static final Handle CONSTANT = new Handle(H_INVOKESTATIC, "java/lang/invoke/MethodHandles", "classDataAt",
        "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;I)Ljava/lang/Object;", false);

    /** These only read. */
    private static final Set<String> READERS = Set.of("EffMessage", "EffActionBar", "EffBroadcast", "EffSendTitle", "EffPlaySound", "EffPlayEffect", "EffHealth",
        "EffPush", "EffCancelEvent", "EffLog", "EffApplyPotionEffect", "EffDrop", "EffOpenInventory");

    static final int MOST_PARAMETERS = 4;

    /** What comes after a line. */
    enum Kind { NEXT, CHECK, IF, GO, LOOP, EXIT, RETURN, WALK, LEAVE }

    record Step(Kind kind, Object then, Object otherwise) {
    }

    final Object trigger;
    final ClassLoader skript;
    final boolean insensitive;
    final Elements elements;
    /** The function whose code this is, if it is one that other code can call. */
    private final Object function;
    private List<String> parameters = List.of();
    private final boolean callable;

    private final List<Object> constants = new ArrayList<>();
    private final Map<Object, Integer> constantAt = new IdentityHashMap<>();
    private final Map<String, Name> names = new LinkedHashMap<>();
    /** All lines that the code can get to. */
    final Map<Object, Step> steps = new IdentityHashMap<>();
    private final List<Object> items = new ArrayList<>();
    /** The same, for the message about an exception. */
    private final Object[] lines;
    private final Map<Object, Integer> itemAt = new IdentityHashMap<>();
    private final Set<String> cells = new LinkedHashSet<>();
    private final Set<Object> loops = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    final Map<Object, Still> guards = new IdentityHashMap<>();
    private final Set<Object> peeked = java.util.Collections.newSetFromMap(new IdentityHashMap<>());

    /** How many parts became code and how many are asked for as before, for the log. */
    int known;
    final Map<String, Integer> asBefore = new LinkedHashMap<>();
    /** Calls in lines that never ran, so that Skript has not looked for their function yet. */
    final Set<Object> missing = java.util.Collections.newSetFromMap(new IdentityHashMap<>());

    Writer(final Object trigger, final boolean insensitive) {
        this.trigger = trigger;
        this.skript = trigger.getClass().getClassLoader();
        this.insensitive = insensitive;
        this.elements = new Elements(this.skript, insensitive);
        final Object handler = trigger.getClass().getName().equals("ch.njol.skript.lang.ReturnableTrigger") ? Tree.get(trigger, "handler") : null;
        this.function = handler != null && this.simpleName(handler).equals("ScriptFunction") ? handler : null;
        this.look();
        this.callable = this.function != null && this.parametersFit();
        this.lines = this.items.toArray();
    }

    private final Map<Object, ItemTest> itemTests = new IdentityHashMap<>();
    /** What the code needs of Skript while it runs. */
    Hands hands;

    /** Finds the loops over players whose body can be left out for those for whom it does nothing. */
    void guard(final Hands hands) {
        Live live = null;
        for (final Object loop : this.loops) {
            final Object expression = Tree.get(loop, "expression");
            if (expression.getClass().getClassLoader() != this.skript || !expression.getClass().getName().equals("ch.njol.skript.expressions.ExprEntities")
                || Tree.call(expression, "getReturnType") != org.bukkit.entity.Player.class || Tree.is(loop, "keyed")) {
                continue;
            }
            live = live == null ? new Live(this) : live;
            final Lines body = Parts.body(this, loop);
            // anything without items is run as fast as it is found out that nothing would happen
            if (body.items && live.isForgotten(loop, body.written)) {
                final Still still = Still.of(hands, body, describe(this.trigger) + ", loop", true, this.insensitive);
                if (still != null) {
                    this.guards.put(loop, still);
                }
            }
        }
    }

    /** Null if the function may give something else for the same arguments, or if this is no function. */
    Answers answers() {
        return this.callable && Tree.call(this.function, "getReturnType") != null ? Answers.of(this.items, this.parameters.size(), this.skript) : null;
    }

    /** Whether the first line leaves for the tree already. */
    boolean isEmpty() {
        final Object first = Tree.get(this.trigger, "first");
        return first == null || this.steps.get(first).kind == Kind.LEAVE;
    }

    /** Whether a part may write local variables that it does not name. */
    private boolean changesAny(final Elements.Uses uses) {
        return uses.all || this.elements.keepsSection;
    }

    /** What was asked as before is only there for the case that the fast way does not fit. */
    private void instead(final Object part) {
        this.asBefore.computeIfPresent(part.getClass().getSimpleName(), (name, count) -> count == 1 ? null : count - 1);
    }

    // --- looking at the trigger

    private void look() {
        final ArrayDeque<Object> todo = new ArrayDeque<>();
        final Object first = Tree.get(this.trigger, "first");
        if (first != null) {
            todo.add(first);
        }
        final Set<Object> seen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        // which loops are peeked at must be known before the first of them is looked at
        this.peeks(first, seen);
        while (!todo.isEmpty()) {
            final Object item = todo.poll();
            if (this.steps.containsKey(item)) {
                continue;
            }
            final Step step = this.step(item);
            this.steps.put(item, step);
            this.itemAt.put(item, this.items.size());
            this.items.add(item);
            if (step.then != null) {
                todo.add(step.then);
            }
            if (step.otherwise != null) {
                todo.add(step.otherwise);
            }
        }
        final Map<String, Boolean> firsts = new LinkedHashMap<>();
        for (final Object item : this.items) {
            for (final Object part : this.parts(item)) {
                final Elements.Uses uses = this.elements.of(part);
                this.cells.addAll(uses.names.keySet());
                firsts.putAll(uses.firsts);
            }
        }
        if (firsts.containsKey(null)) {
            this.cells.clear();
        }
        this.cells.removeAll(firsts.keySet());
    }

    private void peeks(final Object from, final Set<Object> seen) {
        final ArrayDeque<Object> todo = new ArrayDeque<>();
        if (from != null) {
            todo.add(from);
        }
        while (!todo.isEmpty()) {
            final Object item = todo.poll();
            if (!seen.add(item)) {
                continue;
            }
            for (final Object part : this.parts(item)) {
                this.peeked.addAll(this.elements.of(part).peeked);
            }
            if (Tree.extendsClass(item.getClass(), LANG.replace('/', '.') + "TriggerSection")) {
                final Object first = Tree.get(item, "first");
                if (first != null) {
                    todo.add(first);
                }
            }
            final Object next = Tree.call(item, "getActualNext");
            if (next != null) {
                todo.add(next);
            }
        }
    }

    /** What a line looks at itself. A section looks at its condition or its list, not at the lines in it. */
    List<Object> parts(final Object item) {
        final Object part = switch (this.simpleName(item)) {
            case "SecConditional" -> Tree.get(item, "conditional");
            case "SecLoop" -> Tree.get(item, "expression");
            case "EffReturn" -> Tree.get(item, "value");
            case "EffExit", "EffContinue" -> null;
            default -> item;
        };
        return part == null ? List.of() : List.of(part);
    }

    /** The name of one of the classes that are known here, else "". */
    String simpleName(final Object of) {
        final Class<?> type = of.getClass();
        final String name = type.getName();
        return type.getClassLoader() == this.skript && Known.is(name) ? name.substring(name.lastIndexOf('.') + 1) : "";
    }

    private Step step(final Object item) {
        switch (this.simpleName(item)) {
            case "SecConditional" -> {
                final String type = Tree.get(item, "type").toString();
                final Object next = Tree.call(item, "getActualNext");
                final boolean parsed = Tree.is(item, "parseIf");
                if (type.equals("THEN") || parsed && !Tree.is(item, "parseIfPassed")) {
                    return new Step(Kind.GO, next, null);
                }
                final Object section = Tree.is(item, "multiline") ? next : item;
                final Object after = Tree.call(item, "getSkippedNext");
                final Object last = Tree.get(section, "last");
                if (last != null) {
                    // Skript does that each time the section runs
                    Tree.call(last, "setNext", after);
                }
                final Object first = Tree.get(section, "first");
                final Object then = first == null ? after : first;
                return parsed || Tree.get(item, "conditional") == null ? new Step(Kind.GO, then, null) : new Step(Kind.IF, then, next);
            }
            case "SecLoop" -> {
                if (Tree.is(item, "iterableSingle") || this.peeked.contains(item)) {
                    return new Step(Kind.LEAVE, null, null);
                }
                this.loops.add(item);
                final Object first = Tree.get(item, "first");
                return new Step(Kind.LOOP, first == null ? Tree.call(item, "getNext") : first, Tree.call(item, "getActualNext"));
            }
            case "EffExit" -> {
                final Object outer = Tree.get(item, "outerSection");
                if (outer == null) {
                    return this.exits(item) ? new Step(Kind.EXIT, null, null) : new Step(Kind.LEAVE, null, null);
                }
                final Object to = Tree.extendsClass(outer.getClass(), "ch.njol.skript.lang.LoopSection") ? Tree.call(outer, "getActualNext") : Tree.call(outer, "getNext");
                return this.exits(item) ? new Step(Kind.EXIT, to, null) : new Step(Kind.LEAVE, null, null);
            }
            case "EffContinue" -> {
                return this.exits(item) ? new Step(Kind.EXIT, Tree.get(item, "loop"), null) : new Step(Kind.LEAVE, null, null);
            }
            case "EffReturn" -> {
                return this.exits(item) ? new Step(Kind.RETURN, Tree.call(Tree.get(item, "handler"), "getNext"), null) : new Step(Kind.LEAVE, null, null);
            }
            default -> {
                final Class<?> type = item.getClass();
                final Class<?> walks = Tree.owner(type, "walk", 1, org.bukkit.event.Event.class);
                if (walks == null || walks.getName().equals("ch.njol.skript.effects.Delay") || walks.getName().equals("ch.njol.skript.effects.IndeterminateDelay")) {
                    return new Step(Kind.LEAVE, null, null);
                }
                if (!walks.getName().equals("ch.njol.skript.lang.TriggerItem")) {
                    // says itself what comes next, which is the next line most of the time
                    return new Step(Kind.WALK, Tree.call(item, "getNext"), null);
                }
                if (Tree.extendsClass(type, "ch.njol.skript.lang.Effect")) {
                    return new Step(Kind.NEXT, Tree.call(item, "getNext"), null);
                }
                if (Tree.extendsClass(type, "ch.njol.skript.lang.Condition")) {
                    final Object parent = Tree.get(item, "parent");
                    return new Step(Kind.CHECK, Tree.call(item, "getNext"), parent == null ? null : Tree.call(parent, "getNext"));
                }
                return new Step(Kind.LEAVE, null, null);
            }
        }
    }

    /** Whether all sections that a line ends are ones that run here. */
    private boolean exits(final Object item) {
        for (final Object section : (List<?>) Tree.get(item, "sectionsToExit")) {
            if (!this.simpleName(section).equals("SecLoop") || Tree.is(section, "iterableSingle") || this.peeked.contains(section)) {
                return false;
            }
        }
        return true;
    }

    private boolean parametersFit() {
        final Object[] all = parameters(this.function);
        if (all.length > MOST_PARAMETERS || Tree.call(this.function, "getReturnType") != null && !(Boolean) Tree.call(this.function, "isSingle")) {
            return false;
        }
        final List<String> found = new ArrayList<>();
        for (final Object parameter : all) {
            if (!plain(parameter)) {
                return false;
            }
            final String name = (String) Tree.call(parameter, "name");
            found.add(this.insensitive ? name.toLowerCase(java.util.Locale.ENGLISH) : name);
        }
        for (final Object item : this.items) {
            if (this.steps.get(item).kind == Kind.RETURN && (Tree.get(item, "handler") != this.trigger || !this.isOne(Tree.get(item, "value")))) {
                return false;
            }
        }
        this.parameters = found;
        return true;
    }

    static Object[] parameters(final Object function) {
        final Object all = Tree.call(Tree.call(Tree.call(function, "getSignature"), "parameters"), "all");
        return all instanceof final Object[] array ? array : ((java.util.Collection<?>) all).toArray();
    }

    static boolean plain(final Object parameter) {
        if (!(Boolean) Tree.call(parameter, "isSingle")) {
            return false;
        }
        for (final Object modifier : (java.util.Collection<?>) Tree.call(parameter, "modifiers")) {
            // a default value is the only thing that a parameter may have besides
            if (modifier != optional(modifier.getClass().getClassLoader())) {
                return false;
            }
        }
        return true;
    }

    private static Object optional(final ClassLoader skript) {
        try {
            return Class.forName("org.skriptlang.skript.common.function.Parameter$Modifier", true, skript).getField("OPTIONAL").get(null);
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    // --- what is known to give one value or none

    boolean isOne(final Object expression) {
        switch (this.simpleName(expression)) {
            case "Variable" -> {
                return !Tree.is(expression, "list");
            }
            case "VariableString", "LiteralString" -> {
                return true;
            }
            case "SimpleLiteral", "ConvertedLiteral", "SimplifiedLiteral" -> {
                return literal(expression) != null;
            }
            case "ConvertedExpression", "ConvertedKeyProviderExpression" -> {
                return this.isOne(Tree.get(expression, "source"));
            }
            case "PropExprWXYZ", "PropExprName", "ExprLocationOf", "ExprEventExpression" -> {
                return this.isOne(Tree.get(expression, "expr"));
            }
            case "ExprLoopValue", "ExprArithmetic", "ExprEntity" -> {
                return true;
            }
            case "ExprDefaultValue" -> {
                return this.isOne(Tree.get(expression, "values")) && this.isOne(Tree.get(expression, "defaultValues"));
            }
            case "ExprTernary" -> {
                return this.isOne(Tree.get(expression, "ifTrue")) && this.isOne(Tree.get(expression, "ifFalse"));
            }
            default -> {
                if (this.isProperty(expression)) {
                    return this.isOne(Tree.get(expression, "expr"));
                }
                // what Skript itself brings keeps to what it says; an addon may not
                return expression.getClass().getClassLoader() == this.skript && !this.isLiteral(expression)
                    && (Boolean) Tree.call(expression, "isSingle") && (Boolean) Tree.call(expression, "getAnd");
            }
        }
    }

    private boolean isLiteral(final Object expression) {
        return Tree.implementsInterface(expression.getClass(), "ch.njol.skript.lang.Literal");
    }

    static Object literal(final Object expression) {
        final Object[] values = (Object[]) Tree.call(expression, "getArray");
        return values.length == 1 ? values[0] : null;
    }

    /** The item that a script names, if something that may be a block is compared with it. */
    private Object item(final Object first, final Object second) {
        if (!SkriptPatches.BLOCKS.enabled() || !this.simpleName(second).endsWith("Literal")) {
            return null;
        }
        final Object type = Tree.call(first, "getReturnType");
        if (type != Object.class && type != org.bukkit.block.Block.class) {
            return null;
        }
        final Object literal = literal(second);
        return literal != null && literal.getClass().getClassLoader() == this.skript && literal.getClass().getName().equals("ch.njol.skript.aliases.ItemType") ? literal : null;
    }

    /** One value of the property for one of the source, by a method that needs nothing else. */
    private boolean isProperty(final Object expression) {
        final Class<?> type = expression.getClass();
        if (type.getClassLoader() != this.skript || !Tree.extendsClass(type, "ch.njol.skript.expressions.base.SimplePropertyExpression")) {
            return false;
        }
        final Class<?> gets = Tree.owner(type, "get", 2, org.bukkit.event.Event.class);
        final Class<?> array = Tree.owner(type, "getArray", 1, org.bukkit.event.Event.class);
        return gets != null && gets.getName().equals("ch.njol.skript.expressions.base.SimplePropertyExpression") && array != null && array.getName().equals("ch.njol.skript.lang.util.SimpleExpression");
    }

    // --- writing

    /** A profiler shows which trigger it is. */
    private String name() {
        final StringBuilder name = new StringBuilder("WeftCode$");
        describe(this.trigger).codePoints().filter(Character::isJavaIdentifierPart).forEach(name::appendCodePoint);
        return name.toString();
    }

    /** What the class consists of. */
    record Made(byte[] file, List<Object> constants, int size) {
    }

    Made make() {
        final ClassWriter out = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS) {
            @Override
            protected String getCommonSuperClass(final String one, final String other) {
                return OBJECT;
            }
        };
        out.visit(V21, ACC_FINAL | ACC_SUPER | ACC_SYNTHETIC, LANG + this.name(), null, CODE, null);
        final Object script = Tree.get(this.trigger, "script");
        if (script != null) {
            final java.io.File file = (java.io.File) Tree.call(Tree.call(script, "getConfig"), "getFile");
            out.visitSource(file == null ? null : file.getName(), null);
        }
        final MethodVisitor start = out.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null);
        start.visitCode();
        start.visitVarInsn(ALOAD, 0);
        start.visitInsn(this.insensitive ? ICONST_1 : ICONST_0);
        start.visitMethodInsn(INVOKESPECIAL, CODE, "<init>", "(Z)V", false);
        start.visitInsn(RETURN);
        start.visitMaxs(0, 0);
        start.visitEnd();
        int size = new Body(out, false).write();
        if (this.callable) {
            size = Math.max(size, new Body(out, true).write());
            final MethodVisitor callable = out.visitMethod(ACC_PUBLIC, "callable", "()Z", null, null);
            callable.visitCode();
            callable.visitInsn(ICONST_1);
            callable.visitInsn(IRETURN);
            callable.visitMaxs(0, 0);
            callable.visitEnd();
        }
        out.visitEnd();
        return new Made(out.toByteArray(), Arrays.asList(this.constants.toArray()), size);
    }

    private Name name(final String low) {
        return this.names.computeIfAbsent(low, text -> new Name(text, this.insensitive));
    }

    private static final class Cell {
        final Name name;
        /** Where the value is, and what the map of the event has. */
        final int value;
        final int inMap;

        Cell(final Name name, final int value) {
            this.name = name;
            this.value = value;
            this.inMap = value + 1;
        }
    }

    /** One of the two methods: for an event, or for a call with parameters. */
    private final class Body implements More.Site {

        private static final int EVENT_AT = 1;
        private final org.objectweb.asm.commons.CodeSizeEvaluator size;
        private final MethodVisitor to;
        private final boolean call;
        private final int line;
        private final int result;
        private final int had;
        private int free;
        private final Map<String, Cell> cell = new LinkedHashMap<>();
        private final Map<Object, Integer> run = new IdentityHashMap<>();
        private final Map<Object, Label> labels = new IdentityHashMap<>();
        private final Set<Object> written = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        private final ArrayDeque<Object> open = new ArrayDeque<>();
        private final Label end = new Label();
        /** Whether the event may have a map of local variables when this is over. */
        private boolean map;

        Body(final ClassWriter out, final boolean call) {
            this.call = call;
            final String object = "L" + OBJECT + ";";
            this.size = new org.objectweb.asm.commons.CodeSizeEvaluator(call
                ? out.visitMethod(ACC_PUBLIC, "call", "(L" + EVENT + ";" + object.repeat(MOST_PARAMETERS) + ")" + object, null, null)
                : out.visitMethod(ACC_PUBLIC, "run", "(L" + EVENT + ";)Z", null, null));
            this.to = this.size;
            this.free = call ? 2 + MOST_PARAMETERS : 2;
            this.line = this.free++;
            this.result = this.free++;
            this.had = this.free++;
            for (final String name : Writer.this.cells) {
                this.cell.put(name, new Cell(Writer.this.name(name), this.free));
                this.free += 2;
            }
            if (call) {
                for (final String name : Writer.this.parameters) {
                    if (!this.cell.containsKey(name) && !Writer.this.cells.contains(name)) {
                        this.map = true;
                    }
                }
            }
            for (final Object loop : Writer.this.loops) {
                this.run.put(loop, this.free++);
            }
        }

        int write() {
            final MethodVisitor to = this.to;
            to.visitCode();
            this.number(0);
            to.visitVarInsn(ISTORE, this.line);
            if (this.call) {
                to.visitInsn(ACONST_NULL);
                to.visitVarInsn(ASTORE, this.result);
            } else {
                to.visitInsn(ICONST_0);
                to.visitVarInsn(ISTORE, this.result);
            }
            to.visitInsn(ICONST_0);
            to.visitVarInsn(ISTORE, this.had);
            for (final Cell cell : this.cell.values()) {
                to.visitInsn(ACONST_NULL);
                to.visitVarInsn(ASTORE, cell.value);
                to.visitInsn(ACONST_NULL);
                to.visitVarInsn(ASTORE, cell.inMap);
            }
            this.run.values().forEach(at -> {
                to.visitInsn(ACONST_NULL);
                to.visitVarInsn(ASTORE, at);
            });
            final Label start = new Label();
            final Label stop = new Label();
            final Label handler = new Label();
            to.visitTryCatchBlock(start, stop, handler, null);
            to.visitLabel(start);
            if (this.call) {
                for (int i = 0; i < Writer.this.parameters.size(); ++i) {
                    final Cell cell = this.cell.get(Writer.this.parameters.get(i));
                    if (cell != null) {
                        to.visitVarInsn(ALOAD, 2 + i);
                        this.invoke(VARIABLES, "weft$kept", "(Ljava/lang/Object;)Ljava/lang/Object;");
                        to.visitVarInsn(ASTORE, cell.value);
                    } else {
                        final Label none = new Label();
                        to.visitVarInsn(ALOAD, 2 + i);
                        to.visitJumpInsn(IFNULL, none);
                        this.constant(Writer.this.name(Writer.this.parameters.get(i)), NAME);
                        to.visitVarInsn(ALOAD, 2 + i);
                        to.visitVarInsn(ALOAD, EVENT_AT);
                        to.visitInsn(ICONST_1);
                        this.invoke(VARIABLES, "weft$set", "(L" + NAME + ";Ljava/lang/Object;L" + EVENT + ";Z)V");
                        to.visitLabel(none);
                    }
                }
            } else {
                // a command puts its arguments there, an addon anything
                final Label none = new Label();
                to.visitVarInsn(ALOAD, EVENT_AT);
                this.invoke(VARIABLES, "weft$hasLocals", "(L" + EVENT + ";)Z");
                to.visitInsn(DUP);
                to.visitVarInsn(ISTORE, this.had);
                to.visitJumpInsn(IFEQ, none);
                this.fetch(this.cell.values());
                to.visitLabel(none);
            }
            Object item = Tree.get(Writer.this.trigger, "first");
            this.lines(item);
            while ((item = this.open.poll()) != null) {
                if (!this.written.contains(item)) {
                    this.lines(item);
                }
            }
            to.visitLabel(stop);

            // --- an exception
            to.visitLabel(handler);
            final int thrown = this.free++;
            to.visitVarInsn(ASTORE, thrown);
            this.run.forEach((loop, at) -> this.endLoop(loop, at));
            to.visitVarInsn(ALOAD, thrown);
            this.constant(Writer.this.trigger, TRIGGER);
            this.constant(Writer.this.lines, "[Ljava/lang/Object;");
            to.visitVarInsn(ILOAD, this.line);
            this.invoke(TRIGGER, "weft$failed", "(Ljava/lang/Throwable;L" + TRIGGER + ";[Ljava/lang/Object;I)V");
            if (this.call) {
                to.visitInsn(ACONST_NULL);
                to.visitVarInsn(ASTORE, this.result);
            } else {
                to.visitInsn(ICONST_0);
                to.visitVarInsn(ISTORE, this.result);
            }
            final Label over = new Label();
            to.visitJumpInsn(GOTO, over);

            // --- the end
            to.visitLabel(this.end);
            if (!this.call) {
                to.visitInsn(ICONST_1);
                to.visitVarInsn(ISTORE, this.result);
            }
            to.visitLabel(over);
            final Label none = new Label();
            if (!this.map) {
                to.visitVarInsn(ILOAD, this.had);
                to.visitJumpInsn(IFEQ, none);
            }
            to.visitVarInsn(ALOAD, EVENT_AT);
            this.invoke(VARIABLES, "removeLocals", "(L" + EVENT + ";)Lch/njol/skript/variables/VariablesMap;");
            to.visitInsn(POP);
            to.visitLabel(none);
            to.visitVarInsn(this.call ? ALOAD : ILOAD, this.result);
            to.visitInsn(this.call ? ARETURN : IRETURN);
            to.visitMaxs(0, 0);
            to.visitEnd();
            return this.size.getMaxSize();
        }

        // --- lines

        private void lines(final Object first) {
            Object item = first;
            while (true) {
                if (item == null) {
                    this.to.visitJumpInsn(GOTO, this.end);
                    return;
                }
                if (!this.written.add(item)) {
                    this.to.visitJumpInsn(GOTO, this.label(item));
                    return;
                }
                this.to.visitLabel(this.label(item));
                final Integer at = Writer.this.itemAt.get(item);
                this.number(at);
                this.to.visitVarInsn(ISTORE, this.line);
                final Step step = Writer.this.steps.get(item);
                switch (step.kind) {
                    case GO -> {
                    }
                    case NEXT -> this.effect(item);
                    case CHECK -> {
                        this.truth(item);
                        this.to.visitJumpInsn(IFEQ, this.at(step.otherwise));
                    }
                    case IF -> {
                        this.truth(Tree.get(item, "conditional"));
                        this.to.visitJumpInsn(IFEQ, this.at(step.otherwise));
                    }
                    case LOOP -> this.loop(item, step);
                    case EXIT -> this.exit(item);
                    case RETURN -> this.giveBack(item);
                    case WALK -> this.walk(item, step.then);
                    case LEAVE -> {
                        Writer.this.asBefore.merge("rest from " + item.getClass().getSimpleName(), 1, Integer::sum);
                        this.happened("happens", "(Ljava/lang/Object;)V", item);
                        this.map = true;
                        this.flush(this.cell.values());
                        this.leaveLoops();
                        this.constant(item, ITEM);
                        this.rest();
                        return;
                    }
                }
                item = step.then;
            }
        }

        private Label label(final Object item) {
            return this.labels.computeIfAbsent(item, i -> new Label());
        }

        /** Where to jump for this line, which is written later if it is not there yet. */
        private Label at(final Object item) {
            if (item == null) {
                return this.end;
            }
            if (!this.written.contains(item)) {
                this.open.add(item);
            }
            return this.label(item);
        }

        private void exit(final Object item) {
            for (final Object section : (List<?>) Tree.get(item, "sectionsToExit")) {
                this.endLoop(section, this.run.get(section));
            }
        }

        private void endLoop(final Object loop, final int at) {
            final Label none = new Label();
            this.to.visitVarInsn(ALOAD, at);
            this.to.visitJumpInsn(IFNULL, none);
            this.constant(loop, LOOP);
            this.to.visitVarInsn(ALOAD, at);
            this.to.visitMethodInsn(INVOKEVIRTUAL, LOOP, "weft$end", "(L" + RUN + ";)V", false);
            this.to.visitInsn(ACONST_NULL);
            this.to.visitVarInsn(ASTORE, at);
            this.to.visitLabel(none);
        }

        private void loop(final Object loop, final Step step) {
            final int at = this.run.get(loop);
            final Label runs = new Label();
            final Label more = new Label();
            this.to.visitVarInsn(ALOAD, at);
            this.to.visitJumpInsn(IFNONNULL, runs);
            final Elements.Uses uses = Writer.this.elements.of(Tree.get(loop, "expression"));
            this.flush(uses);
            this.constant(loop, LOOP);
            this.to.visitVarInsn(ALOAD, EVENT_AT);
            this.to.visitMethodInsn(INVOKEVIRTUAL, LOOP, "weft$start", "(L" + EVENT + ";)L" + RUN + ";", false);
            this.to.visitVarInsn(ASTORE, at);
            this.reload(uses);
            this.to.visitLabel(runs);
            // a filter or a transformation works out each value when it is asked for the next one, with the variables of that moment
            final boolean later = !Writer.this.simpleName(Tree.get(loop, "expression")).equals("Variable");
            if (later) {
                this.flush(uses);
            }
            this.to.visitVarInsn(ALOAD, at);
            this.invoke(RUN, "next", "(L" + RUN + ";)Z");
            if (later && Writer.this.changesAny(uses)) {
                this.reload(uses);
            }
            this.to.visitJumpInsn(IFNE, more);
            this.endLoop(loop, at);
            this.happened("over", "()V", null);
            this.to.visitJumpInsn(GOTO, this.at(step.otherwise));
            this.to.visitLabel(more);
            final Still guard = Writer.this.guards.get(loop);
            if (guard != null) {
                this.constant(guard, STILL);
                this.to.visitVarInsn(ALOAD, at);
                this.to.visitFieldInsn(GETFIELD, RUN, "current", "Ljava/lang/Object;");
                this.to.visitVarInsn(ALOAD, EVENT_AT);
                this.to.visitMethodInsn(INVOKEVIRTUAL, STILL, "nothing", "(Ljava/lang/Object;L" + EVENT + ";)Z", false);
                this.to.visitJumpInsn(IFNE, this.label(loop));
            }
        }

        private void giveBack(final Object item) {
            final Object value = Tree.get(item, "value");
            if (this.call) {
                this.value(value);
                this.check(value);
                this.to.visitVarInsn(ASTORE, this.result);
            } else {
                final Elements.Uses uses = Writer.this.elements.of(value);
                this.flush(uses);
                this.constant(Tree.get(item, "handler"), LANG + "ReturnHandler");
                this.to.visitVarInsn(ALOAD, EVENT_AT);
                this.constant(value, EXPRESSION);
                this.to.visitMethodInsn(INVOKEINTERFACE, LANG + "ReturnHandler", "returnValues", "(L" + EVENT + ";L" + EXPRESSION + ";)V", true);
                this.reload(uses);
            }
            this.exit(item);
        }

        /** A line that says itself what comes next. It may also end the trigger and let the rest run later. */
        private void walk(final Object item, final Object next) {
            Writer.this.asBefore.merge(item.getClass().getSimpleName(), 1, Integer::sum);
            this.happened("happens", "(Ljava/lang/Object;)V", item);
            this.map = true;
            this.flush(this.cell.values());
            final int other = this.free++;
            final Label same = new Label();
            this.constant(item, ITEM);
            this.to.visitVarInsn(ALOAD, EVENT_AT);
            this.to.visitMethodInsn(INVOKEVIRTUAL, ITEM, "walk", "(L" + EVENT + ";)L" + ITEM + ";", false);
            this.to.visitInsn(DUP);
            this.to.visitVarInsn(ASTORE, other);
            if (next == null) {
                this.to.visitJumpInsn(IFNULL, same);
            } else {
                this.constant(next, ITEM);
                this.to.visitJumpInsn(IF_ACMPEQ, same);
            }
            this.leaveLoops();
            this.to.visitVarInsn(ALOAD, other);
            this.rest();
            this.to.visitLabel(same);
            if (next == null) {
                this.leaveLoops();
            }
            this.fetch(this.cell.values());
        }

        /** From here on the loops run in the tree, which finds everything where it would have put it itself. */
        private void leaveLoops() {
            this.run.forEach((loop, at) -> {
                final Label none = new Label();
                this.to.visitVarInsn(ALOAD, at);
                this.to.visitJumpInsn(IFNULL, none);
                this.constant(loop, LOOP);
                this.to.visitVarInsn(ALOAD, at);
                this.to.visitMethodInsn(INVOKEVIRTUAL, LOOP, "weft$leave", "(L" + RUN + ";)V", false);
                this.to.visitInsn(ACONST_NULL);
                this.to.visitVarInsn(ASTORE, at);
                this.to.visitLabel(none);
            });
        }

        /** Runs the trigger in the tree from the line on the stack, which may be null, and is over then. */
        private void rest() {
            this.to.visitVarInsn(ALOAD, EVENT_AT);
            this.invoke(ITEM, "walk", "(L" + ITEM + ";L" + EVENT + ";)Z");
            if (this.call) {
                this.to.visitInsn(POP);
                this.constant(Writer.this.function, FUNCTION + "ScriptFunction");
                this.to.visitMethodInsn(INVOKEVIRTUAL, FUNCTION + "ScriptFunction", "weft$returned", "()Ljava/lang/Object;", false);
                this.to.visitVarInsn(ASTORE, this.result);
                this.to.visitJumpInsn(GOTO, this.end);
            } else {
                // false if something went wrong there
                this.to.visitVarInsn(ISTORE, this.result);
                this.to.visitVarInsn(ALOAD, EVENT_AT);
                this.invoke(VARIABLES, "removeLocals", "(L" + EVENT + ";)Lch/njol/skript/variables/VariablesMap;");
                this.to.visitInsn(POP);
                this.to.visitVarInsn(ILOAD, this.result);
                this.to.visitInsn(IRETURN);
            }
        }

        private void effect(final Object item) {
            switch (Writer.this.simpleName(item)) {
                case "EffChange" -> {
                    if (this.change(item) || this.changeOther(item)) {
                        ++Writer.this.known;
                        return;
                    }
                }
                case "EffFunctionCall" -> {
                    final Label slow = new Label();
                    final Label done = new Label();
                    if (this.function(Tree.get(item, "reference"), slow)) {
                        ++Writer.this.known;
                        this.to.visitInsn(POP);
                        this.to.visitJumpInsn(GOTO, done);
                        this.to.visitLabel(slow);
                        this.asBefore(item);
                        Writer.this.instead(item);
                        this.to.visitLabel(done);
                        return;
                    }
                }
                default -> {
                }
            }
            this.asBefore(item);
        }

        /** With -Dweft.verify=true: tells {@link Still} what happens. */
        private void happened(final String method, final String descriptor, final Object item) {
            if (Weft.VERIFY) {
                if (item != null) {
                    this.constant(item, OBJECT);
                }
                this.invoke(STILL, method, descriptor);
            }
        }

        private void asBefore(final Object item) {
            this.happened("happens", "(Ljava/lang/Object;)V", item);
            Writer.this.asBefore.merge(item.getClass().getSimpleName(), 1, Integer::sum);
            final Elements.Uses uses = Writer.this.elements.of(item);
            this.flush(uses);
            this.constant(item, LANG + "Effect");
            this.to.visitVarInsn(ALOAD, EVENT_AT);
            this.to.visitMethodInsn(INVOKEVIRTUAL, LANG + "Effect", "execute", "(L" + EVENT + ";)V", false);
            // what a reader is given may still be a section, or come from an addon
            if (item.getClass().getClassLoader() != Writer.this.skript || !READERS.contains(item.getClass().getSimpleName()) || Writer.this.changesAny(uses)) {
                this.reload(uses);
            }
        }

        /** Changing something else than a variable to one text, or to what a variable has: only the change itself is left to Skript. */
        private boolean changeOther(final Object item) {
            final Object changed = Tree.get(item, "changed");
            final Object changer = Tree.get(item, "changer");
            final String by = changer == null ? "" : Writer.this.simpleName(changer);
            final Class<?> type;
            switch (by) {
                case "VariableString", "LiteralString" -> type = String.class;
                case "Variable" -> {
                    if (Tree.is(changer, "list") || !this.nameKnown(changer)) {
                        return false;
                    }
                    type = (Class<?>) Tree.get(changer, "superType");
                }
                default -> {
                    return false;
                }
            }
            if (Writer.this.simpleName(changed).equals("Variable") || !Writer.this.isOne(changer)) {
                return false;
            }
            this.happened("happens", "(Ljava/lang/Object;)V", item);
            this.value(changer);
            this.check(changer);
            final Sidebar sidebar = type == String.class && Tree.get(item, "mode").toString().equals("SET") ? Sidebar.of(Writer.this, changed) : null;
            final Label has = new Label();
            final int text = this.free++;
            if (sidebar != null) {
                this.to.visitVarInsn(ASTORE, text);
                this.sidebar(sidebar, text, "has", "Z");
                this.to.visitJumpInsn(IFNE, has);
                this.to.visitVarInsn(ALOAD, text);
            }
            final Elements.Uses uses = Writer.this.elements.of(changed);
            this.flush(uses);
            this.constant(changed, EXPRESSION);
            this.constant(type, "java/lang/Class");
            this.constant(Tree.get(item, "mode"), "ch/njol/skript/classes/Changer$ChangeMode");
            this.to.visitVarInsn(ALOAD, EVENT_AT);
            this.invoke(TRIGGER, "weft$change", "(Ljava/lang/Object;L" + EXPRESSION + ";Ljava/lang/Class;Lch/njol/skript/classes/Changer$ChangeMode;L" + EVENT + ";)V");
            this.reload(uses);
            if (sidebar != null) {
                this.sidebar(sidebar, text, "got", "V");
                this.to.visitLabel(has);
            }
            return true;
        }

        private void sidebar(final Sidebar sidebar, final int text, final String method, final String returns) {
            this.to.visitVarInsn(ALOAD, text);
            this.value(sidebar.player());
            this.constant(sidebar, SIDEBAR);
            this.invoke(SIDEBAR, method, "(Ljava/lang/Object;Ljava/lang/Object;L" + SIDEBAR + ";)" + returns);
        }

        /** Changing one variable to, or by, one value. */
        private boolean change(final Object item) {
            final Object changed = Tree.get(item, "changed");
            final Object changer = Tree.get(item, "changer");
            final String mode = Tree.get(item, "mode").toString();
            if (!Writer.this.simpleName(changed).equals("Variable") || Tree.is(changed, "list") || !this.nameKnown(changed)) {
                return false;
            }
            switch (mode) {
                case "DELETE" -> {
                    this.to.visitInsn(ACONST_NULL);
                    this.store(changed);
                    return true;
                }
                case "SET" -> {
                    if (changer == null || !Writer.this.isOne(changer)) {
                        return false;
                    }
                    this.value(changer);
                    this.check(changer);
                    this.invoke(TRIGGER, "weft$copy", "(Ljava/lang/Object;)Ljava/lang/Object;");
                    this.store(changed);
                    return true;
                }
                case "ADD", "REMOVE" -> {
                    // an inventory in a variable changes itself: its name is made once more then, so making it must do nothing else
                    if (changer == null || !Writer.this.isOne(changer) || !Pure.is(changed, Writer.this.skript)) {
                        return false;
                    }
                    final Label nothing = new Label();
                    final Label same = new Label();
                    final Label other = new Label();
                    this.value(changer);
                    this.check(changer);
                    this.invoke(TRIGGER, "weft$copy", "(Ljava/lang/Object;)Ljava/lang/Object;");
                    final int by = this.free++;
                    this.to.visitInsn(DUP);
                    this.to.visitVarInsn(ASTORE, by);
                    this.to.visitJumpInsn(IFNULL, nothing);
                    this.raw(changed);
                    this.to.visitVarInsn(ALOAD, by);
                    this.constant(operator(Writer.this.skript, mode.equals("ADD") ? "ADDITION" : "SUBTRACTION"), "org/skriptlang/skript/lang/arithmetic/Operator");
                    this.invoke(TRIGGER, "weft$sum", "(Ljava/lang/Object;Ljava/lang/Object;Lorg/skriptlang/skript/lang/arithmetic/Operator;)Ljava/lang/Object;");
                    this.to.visitInsn(DUP);
                    this.to.visitFieldInsn(GETSTATIC, CODE, "SAME", "Ljava/lang/Object;");
                    this.to.visitJumpInsn(IF_ACMPEQ, same);
                    this.to.visitInsn(DUP);
                    this.to.visitFieldInsn(GETSTATIC, CODE, "OTHER", "Ljava/lang/Object;");
                    this.to.visitJumpInsn(IF_ACMPEQ, other);
                    this.store(changed);
                    this.to.visitJumpInsn(GOTO, nothing);
                    this.to.visitLabel(other);
                    this.to.visitInsn(POP);
                    final Elements.Uses uses = Writer.this.elements.of(changed);
                    this.flush(uses);
                    this.constant(changed, EXPRESSION);
                    this.to.visitVarInsn(ALOAD, EVENT_AT);
                    this.to.visitInsn(ICONST_1);
                    this.to.visitTypeInsn(ANEWARRAY, OBJECT);
                    this.to.visitInsn(DUP);
                    this.to.visitInsn(ICONST_0);
                    this.to.visitVarInsn(ALOAD, by);
                    this.to.visitInsn(AASTORE);
                    this.constant(Tree.get(item, "mode"), "ch/njol/skript/classes/Changer$ChangeMode");
                    this.to.visitMethodInsn(INVOKEINTERFACE, EXPRESSION, "change", "(L" + EVENT + ";[Ljava/lang/Object;Lch/njol/skript/classes/Changer$ChangeMode;)V", true);
                    this.reload(uses);
                    this.to.visitJumpInsn(GOTO, nothing);
                    this.to.visitLabel(same);
                    this.to.visitInsn(POP);
                    this.to.visitLabel(nothing);
                    return true;
                }
                default -> {
                    return false;
                }
            }
        }

        // --- variables

        private Cell cellOf(final Object variable) {
            if (!Tree.is(variable, "local")) {
                return null;
            }
            final Object text = Tree.get(variable, "name");
            if (!Tree.is(text, "isSimple")) {
                return null;
            }
            final String simple = (String) Tree.get(text, "simple");
            return this.cell.get(Writer.this.insensitive ? simple.toLowerCase(java.util.Locale.ENGLISH) : simple);
        }

        /** Whether the name of a variable can be made here. */
        private boolean nameKnown(final Object variable) {
            final Object text = Tree.get(variable, "name");
            if (!Writer.this.simpleName(text).equals("VariableString") && !Writer.this.simpleName(text).equals("LiteralString")) {
                return false;
            }
            if (!Tree.is(text, "isSimple")) {
                for (final Object part : (Object[]) Tree.get(text, "strings")) {
                    if (!(part instanceof String) && !(Tree.implementsInterface(part.getClass(), "ch.njol.skript.lang.Expression") && Writer.this.isOne(part))) {
                        return false;
                    }
                }
            }
            return true;
        }

        /** Leaves the finished name. */
        private void name(final Object variable) {
            final Object text = Tree.get(variable, "name");
            final Names names = (Names) Tree.call(text, "weft$names", Writer.this.insensitive);
            if (names.only != null) {
                this.constant(names.only, NAME);
            } else if (names.value >= 0) {
                this.constant(text, LANG + "VariableString");
                this.value(((Object[]) Tree.get(text, "strings"))[names.value]);
                this.to.visitMethodInsn(INVOKEVIRTUAL, LANG + "VariableString", "weft$named", "(Ljava/lang/Object;)L" + NAME + ";", false);
            } else {
                this.to.visitTypeInsn(NEW, NAME);
                this.to.visitInsn(DUP);
                this.join(text);
                this.to.visitInsn(Writer.this.insensitive ? ICONST_1 : ICONST_0);
                this.to.visitMethodInsn(INVOKESPECIAL, NAME, "<init>", "(Ljava/lang/String;Z)V", false);
            }
        }

        /** Leaves the value of a variable as it was stored. */
        private void raw(final Object variable) {
            final Cell cell = this.cellOf(variable);
            if (cell != null) {
                final Label done = new Label();
                this.to.visitVarInsn(ALOAD, cell.value);
                this.to.visitInsn(DUP);
                this.to.visitTypeInsn(INSTANCEOF, "org/bukkit/entity/Player");
                this.to.visitJumpInsn(IFEQ, done);
                this.invoke(TRIGGER, "weft$player", "(Ljava/lang/Object;)Ljava/lang/Object;");
                this.to.visitInsn(DUP);
                this.to.visitVarInsn(ASTORE, cell.value);
                this.to.visitLabel(done);
                return;
            }
            this.name(variable);
            this.to.visitVarInsn(ALOAD, EVENT_AT);
            this.to.visitInsn(Tree.is(variable, "local") ? ICONST_1 : ICONST_0);
            this.invoke(TRIGGER, "weft$read", "(L" + NAME + ";L" + EVENT + ";Z)Ljava/lang/Object;");
        }

        /** Takes the value from the stack. */
        private void store(final Object variable) {
            final Cell cell = this.cellOf(variable);
            if (cell != null) {
                this.invoke(VARIABLES, "weft$kept", "(Ljava/lang/Object;)Ljava/lang/Object;");
                this.to.visitVarInsn(ASTORE, cell.value);
                return;
            }
            final boolean local = Tree.is(variable, "local");
            this.map |= local;
            this.name(variable);
            this.to.visitInsn(SWAP);
            this.to.visitVarInsn(ALOAD, EVENT_AT);
            this.to.visitInsn(local ? ICONST_1 : ICONST_0);
            this.invoke(VARIABLES, "weft$set", "(L" + NAME + ";Ljava/lang/Object;L" + EVENT + ";Z)V");
        }

        private void flush(final Elements.Uses uses) {
            this.map |= uses.all || Writer.this.elements.keepsSection;
            this.flush(this.used(uses));
        }

        private void reload(final Elements.Uses uses) {
            this.fetch(this.used(uses));
        }

        private java.util.Collection<Cell> used(final Elements.Uses uses) {
            if (uses.all || Writer.this.elements.keepsSection) {
                return this.cell.values();
            }
            this.map |= !uses.names.isEmpty() || !uses.firsts.isEmpty();
            final List<Cell> found = new ArrayList<>();
            for (final String name : uses.names.keySet()) {
                final Cell cell = this.cell.get(name);
                if (cell != null) {
                    found.add(cell);
                }
            }
            return found;
        }

        /** Puts local variables where Skript looks for them. */
        private void flush(final java.util.Collection<Cell> cells) {
            for (final Cell cell : cells) {
                final Label same = new Label();
                this.to.visitVarInsn(ALOAD, cell.value);
                this.to.visitVarInsn(ALOAD, cell.inMap);
                this.to.visitJumpInsn(IF_ACMPEQ, same);
                this.to.visitVarInsn(ALOAD, EVENT_AT);
                this.constant(cell.name, NAME);
                this.to.visitVarInsn(ALOAD, cell.value);
                this.to.visitInsn(DUP);
                this.to.visitVarInsn(ASTORE, cell.inMap);
                this.invoke(VARIABLES, "weft$flush", "(L" + EVENT + ";L" + NAME + ";Ljava/lang/Object;)V");
                this.to.visitLabel(same);
            }
        }

        private void fetch(final java.util.Collection<Cell> cells) {
            for (final Cell cell : cells) {
                this.constant(cell.name, NAME);
                this.to.visitVarInsn(ALOAD, EVENT_AT);
                this.to.visitInsn(ICONST_1);
                this.invoke(VARIABLES, "weft$get", "(L" + NAME + ";L" + EVENT + ";Z)Ljava/lang/Object;");
                this.to.visitInsn(DUP);
                this.to.visitVarInsn(ASTORE, cell.value);
                this.to.visitVarInsn(ASTORE, cell.inMap);
            }
        }

        // --- expressions; each leaves one value or null

        @Override
        public void value(final Object expression) {
            ++Writer.this.known;
            switch (Writer.this.simpleName(expression)) {
                case "Variable" -> {
                    if (Tree.is(expression, "list") || !this.nameKnown(expression)) {
                        this.ask(expression);
                        return;
                    }
                    this.raw(expression);
                    this.typed((Class<?>[]) Tree.get(expression, "types"));
                }
                case "VariableString", "LiteralString" -> this.join(expression);
                case "SimpleLiteral", "ConvertedLiteral", "SimplifiedLiteral" -> {
                    final Object value = literal(expression);
                    if (value instanceof String) {
                        this.to.visitLdcInsn(value);
                    } else {
                        this.constant(value, OBJECT);
                    }
                }
                case "ConvertedExpression", "ConvertedKeyProviderExpression" -> {
                    this.value(Tree.get(expression, "source"));
                    this.constant(Tree.get(expression, "converter"), CONVERTER);
                    this.invoke(TRIGGER, "weft$convert", "(Ljava/lang/Object;L" + CONVERTER + ";)Ljava/lang/Object;");
                }
                case "ExprLocationOf", "ExprEventExpression" -> this.value(Tree.get(expression, "expr"));
                case "PropExprWXYZ", "PropExprName" -> {
                    this.constant(expression, PROPERTY);
                    this.to.visitVarInsn(ALOAD, EVENT_AT);
                    this.value(Tree.get(expression, "expr"));
                    this.to.visitMethodInsn(INVOKEVIRTUAL, PROPERTY, "weft$of", "(L" + EVENT + ";Ljava/lang/Object;)Ljava/lang/Object;", false);
                }
                case "EventValueExpression" -> {
                    if (!Tree.is(expression, "single")) {
                        this.ask(expression);
                        return;
                    }
                    this.constant(expression, EVENT_VALUE);
                    this.to.visitVarInsn(ALOAD, EVENT_AT);
                    this.to.visitMethodInsn(INVOKEVIRTUAL, EVENT_VALUE, "weft$value", "(L" + EVENT + ";)Ljava/lang/Object;", false);
                }
                case "ExprEntity" -> {
                    this.value(Tree.get(expression, "entity"));
                    this.constant(Tree.get(expression, "type"), "ch/njol/skript/entity/EntityData");
                    this.invoke(TRIGGER, "weft$entity", "(Ljava/lang/Object;Lch/njol/skript/entity/EntityData;)Ljava/lang/Object;");
                }
                case "ExprLoopValue" -> {
                    final Integer at = this.run.get(Tree.get(expression, "loop"));
                    final String state = Tree.get(expression, "selectedState").toString();
                    if (at == null || state.equals("NEXT")) {
                        this.ask(expression);
                        return;
                    }
                    this.to.visitVarInsn(ALOAD, at);
                    this.to.visitFieldInsn(GETFIELD, RUN, state.equals("CURRENT") ? "current" : "previous", "Ljava/lang/Object;");
                    if (Tree.is(expression, "isKeyedLoop")) {
                        this.to.visitInsn(Tree.is(expression, "isIndex") ? ICONST_1 : ICONST_0);
                        this.invoke(TRIGGER, "weft$looped", "(Ljava/lang/Object;Z)Ljava/lang/Object;");
                    }
                }
                case "ExprDefaultValue" -> {
                    if (!Writer.this.isOne(expression)) {
                        this.ask(expression);
                        return;
                    }
                    final Label there = new Label();
                    this.value(Tree.get(expression, "values"));
                    this.to.visitInsn(DUP);
                    this.to.visitJumpInsn(IFNONNULL, there);
                    this.to.visitInsn(POP);
                    this.value(Tree.get(expression, "defaultValues"));
                    this.to.visitLabel(there);
                }
                case "ExprTernary" -> {
                    if (!Writer.this.isOne(expression)) {
                        this.ask(expression);
                        return;
                    }
                    final Label not = new Label();
                    final Label done = new Label();
                    this.truth(Tree.get(expression, "condition"));
                    this.to.visitJumpInsn(IFEQ, not);
                    this.value(Tree.get(expression, "ifTrue"));
                    this.to.visitJumpInsn(GOTO, done);
                    this.to.visitLabel(not);
                    this.value(Tree.get(expression, "ifFalse"));
                    this.to.visitLabel(done);
                }
                case "ExprArithmetic" -> this.calculation(Tree.get(expression, "arithmeticGettable"));
                case "ExprNow" -> {
                    this.to.visitTypeInsn(NEW, "ch/njol/skript/util/Date");
                    this.to.visitInsn(DUP);
                    this.to.visitMethodInsn(INVOKESPECIAL, "ch/njol/skript/util/Date", "<init>", "()V", false);
                }
                case "ExprFunctionCall" -> {
                    final Label slow = new Label();
                    final Label done = new Label();
                    if (this.function(Tree.get(expression, "reference"), slow)) {
                        this.typed((Class<?>[]) Tree.get(expression, "returnTypes"));
                        this.to.visitJumpInsn(GOTO, done);
                        this.to.visitLabel(slow);
                        this.ask(expression);
                        Writer.this.instead(expression);
                        this.to.visitLabel(done);
                    } else {
                        this.ask(expression);
                    }
                }
                default -> {
                    if (this.more(expression)) {
                        return;
                    }
                    if (Writer.this.isProperty(expression) && Writer.this.isOne(expression)) {
                        this.value(Tree.get(expression, "expr"));
                        this.constant(expression, CONVERTER);
                        this.invoke(TRIGGER, "weft$convert", "(Ljava/lang/Object;L" + CONVERTER + ";)Ljava/lang/Object;");
                    } else {
                        this.ask(expression);
                    }
                }
            }
        }

        /** One of the parts that {@link More} knows. */
        private boolean more(final Object expression) {
            if (!SkriptPatches.MORE.enabled() || !Writer.this.isOne(expression)) {
                return false;
            }
            if (!SkriptPatches.MORE.tested()) {
                return More.value(Writer.this, expression, this);
            }
            // both ways, to compare them in one run
            final Label off = new Label();
            final Label done = new Label();
            if (!More.knows(Writer.this, expression)) {
                return false;
            }
            this.invoke(CODE, "moreOn", "()Z");
            this.to.visitJumpInsn(IFEQ, off);
            More.value(Writer.this, expression, this);
            this.to.visitJumpInsn(GOTO, done);
            this.to.visitLabel(off);
            this.ask(expression);
            this.to.visitLabel(done);
            return true;
        }

        private boolean moreHolds(final Object condition) {
            if (!SkriptPatches.MORE.enabled() || !More.knows(Writer.this, condition)) {
                return false;
            }
            final Label off = new Label();
            final Label done = new Label();
            if (SkriptPatches.MORE.tested()) {
                this.invoke(CODE, "moreOn", "()Z");
                this.to.visitJumpInsn(IFEQ, off);
            }
            More.truth(Writer.this, condition, this);
            this.check(condition);
            if (SkriptPatches.MORE.tested()) {
                this.to.visitJumpInsn(GOTO, done);
                this.to.visitLabel(off);
                this.askHolds(condition);
                this.to.visitLabel(done);
            }
            return true;
        }

        private void askHolds(final Object condition) {
            --Writer.this.known;
            Writer.this.asBefore.merge(condition.getClass().getSimpleName(), 1, Integer::sum);
            final Elements.Uses uses = Writer.this.elements.of(condition);
            this.flush(uses);
            this.constant(condition, LANG + "Condition");
            this.to.visitVarInsn(ALOAD, EVENT_AT);
            this.to.visitMethodInsn(INVOKEVIRTUAL, LANG + "Condition", "check", "(L" + EVENT + ";)Z", false);
            this.reload(uses);
        }

        /** The expression's own way, for one value. */
        @Override
        public void ask(final Object expression) {
            --Writer.this.known;
            Writer.this.asBefore.merge(expression.getClass().getSimpleName(), 1, Integer::sum);
            final Elements.Uses uses = Writer.this.elements.of(expression);
            this.flush(uses);
            this.constant(expression, EXPRESSION);
            this.to.visitVarInsn(ALOAD, EVENT_AT);
            this.to.visitMethodInsn(INVOKEINTERFACE, EXPRESSION, "getArray", "(L" + EVENT + ";)[Ljava/lang/Object;", true);
            this.invoke(TRIGGER, "weft$one", "([Ljava/lang/Object;)Ljava/lang/Object;");
            this.reload(uses);
        }

        private void typed(final Class<?>[] types) {
            for (final Class<?> type : types) {
                if (type == Object.class) {
                    return;
                }
            }
            this.constant(types, "[Ljava/lang/Class;");
            this.invoke(TRIGGER, "weft$typed", "(Ljava/lang/Object;[Ljava/lang/Class;)Ljava/lang/Object;");
        }

        /** Leaves a text. */
        private void join(final Object text) {
            if (Tree.is(text, "isSimple")) {
                this.to.visitLdcInsn(Tree.get(text, "simple"));
                return;
            }
            final Object mode = Tree.get(text, "mode");
            this.to.visitTypeInsn(NEW, "java/lang/StringBuilder");
            this.to.visitInsn(DUP);
            this.to.visitMethodInsn(INVOKESPECIAL, "java/lang/StringBuilder", "<init>", "()V", false);
            for (final Object part : (Object[]) Tree.get(text, "strings")) {
                if (!Tree.implementsInterface(part.getClass(), "ch.njol.skript.lang.Expression")) {
                    this.to.visitLdcInsn(String.valueOf(part));
                } else if (Writer.this.isOne(part)) {
                    this.value(part);
                    this.constant(mode, MODE);
                    this.invoke(TRIGGER, "weft$text", "(Ljava/lang/Object;L" + MODE + ";)Ljava/lang/String;");
                } else {
                    Writer.this.asBefore.merge(part.getClass().getSimpleName(), 1, Integer::sum);
                    final Elements.Uses uses = Writer.this.elements.of(part);
                    this.flush(uses);
                    this.constant(part, EXPRESSION);
                    this.to.visitVarInsn(ALOAD, EVENT_AT);
                    this.to.visitMethodInsn(INVOKEINTERFACE, EXPRESSION, "getArray", "(L" + EVENT + ";)[Ljava/lang/Object;", true);
                    this.reload(uses);
                    this.to.visitInsn(ICONST_1);
                    this.constant(mode, MODE);
                    this.invoke(CLASSES, "toString", "([Ljava/lang/Object;ZL" + MODE + ";)Ljava/lang/String;");
                }
                this.to.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false);
            }
            this.to.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "toString", "()Ljava/lang/String;", false);
        }

        private void calculation(final Object part) {
            if (!part.getClass().getName().equals("ch.njol.skript.expressions.arithmetic.ArithmeticChain")) {
                final Object expression = Tree.get(part, "expression");
                this.single(expression);
                this.constant(Tree.call(expression, "getReturnType"), "java/lang/Class");
                this.invoke(TRIGGER, "weft$orDefault", "(Ljava/lang/Object;Ljava/lang/Class;)Ljava/lang/Object;");
                return;
            }
            final Object left = Tree.get(part, "left");
            final Object right = Tree.get(part, "right");
            final Object info = Tree.get(part, "operationInfo");
            final Label none = new Label();
            final Label done = new Label();
            this.calculation(left);
            if (left.getClass() == part.getClass()) {
                this.to.visitInsn(DUP);
                this.to.visitJumpInsn(IFNULL, none);
            }
            this.calculation(right);
            if (info == null) {
                final int second = this.free++;
                final int first = this.free++;
                this.to.visitVarInsn(ASTORE, second);
                this.to.visitVarInsn(ASTORE, first);
                this.constant(part, ARITHMETIC + "ArithmeticChain");
                this.to.visitVarInsn(ALOAD, first);
                this.to.visitVarInsn(ALOAD, second);
                this.to.visitMethodInsn(INVOKEVIRTUAL, ARITHMETIC + "ArithmeticChain", "weft$of", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", false);
            } else {
                this.constant(Tree.call(info, "operation"), "org/skriptlang/skript/lang/arithmetic/Operation");
                this.constant(part, ARITHMETIC + "ArithmeticChain");
                this.invoke(ARITHMETIC + "ArithmeticChain", "weft$known",
                    "(Ljava/lang/Object;Ljava/lang/Object;Lorg/skriptlang/skript/lang/arithmetic/Operation;L" + ARITHMETIC + "ArithmeticChain;)Ljava/lang/Object;");
            }
            this.to.visitLabel(none);
            this.to.visitLabel(done);
        }

        /** getSingle of any expression. */
        private void single(final Object expression) {
            if (Writer.this.isOne(expression)) {
                this.value(expression);
                return;
            }
            Writer.this.asBefore.merge(expression.getClass().getSimpleName(), 1, Integer::sum);
            final Elements.Uses uses = Writer.this.elements.of(expression);
            this.flush(uses);
            this.constant(expression, EXPRESSION);
            this.to.visitVarInsn(ALOAD, EVENT_AT);
            this.to.visitMethodInsn(INVOKEINTERFACE, EXPRESSION, "getSingle", "(L" + EVENT + ";)Ljava/lang/Object;", true);
            this.reload(uses);
        }

        /** Calls a function and leaves what it returns, not converted yet. Jumps with an empty stack if it has to be done as before. */
        private boolean function(final Object reference, final Label slow) {
            if (!reference.getClass().getName().equals(REFERENCE.replace('/', '.'))) {
                return false;
            }
            Object function = Tree.get(reference, "cachedFunction");
            if (function == null && Compiler.AT_ONCE) {
                // looking for it is for the server thread alone
                function = Tree.call(reference, "function");
            }
            if (function == null) {
                Writer.this.missing.add(reference);
            }
            final Map<?, ?> arguments = (Map<?, ?>) Tree.get(reference, "cachedArguments");
            if (function == null || arguments == null || function.getClass().getClassLoader() != Writer.this.skript || callsAreEvents(Writer.this.skript)) {
                return false;
            }
            final Object[] wanted = parameters(function);
            if (wanted.length > MOST_PARAMETERS) {
                return false;
            }
            // by the names of the parameters; null for those that are not given
            final Object[] given = new Object[wanted.length];
            int found = 0;
            for (int i = 0; i < wanted.length; ++i) {
                if (!plain(wanted[i])) {
                    return false;
                }
                final Object argument = arguments.get(Tree.call(wanted[i], "name"));
                if (argument != null) {
                    ++found;
                    given[i] = Tree.get(argument, "expression");
                    if (!Writer.this.isOne(given[i])) {
                        return false;
                    }
                }
            }
            if (found != arguments.size()) {
                return false;
            }
            final String type = function.getClass().getName();
            final String name = (String) Tree.call(function, "getName");
            final boolean script = type.equals("ch.njol.skript.lang.function.ScriptFunction");
            final boolean floor = type.equals("org.skriptlang.skript.common.function.DefaultFunctionImpl") && name.equals("floor") && given.length == 1 && found == 1;
            final boolean simple = type.startsWith("ch.njol.skript.classes.data.DefaultFunctions$") && Tree.extendsClass(function.getClass(), "ch.njol.skript.lang.function.SimpleJavaFunction")
                && given.length >= 1 && given.length <= 2;
            if (!script && !floor && !simple) {
                return false;
            }
            if (simple) {
                for (final Object parameter : wanted) {
                    if (this.byDefault(parameter) == null && Tree.get(parameter, "def") != null) {
                        return false;
                    }
                }
            }
            final Label fits = new Label();
            this.constant(reference, REFERENCE);
            this.constant(function, OBJECT);
            this.to.visitMethodInsn(INVOKEVIRTUAL, REFERENCE, "weft$is", "(Ljava/lang/Object;)Z", false);
            this.to.visitJumpInsn(IFNE, fits);
            // a script was loaded again, so this code is for a function that is not there any more
            this.constant(Writer.this.trigger, TRIGGER);
            this.to.visitMethodInsn(INVOKEVIRTUAL, TRIGGER, "weft$again", "()V", false);
            this.to.visitJumpInsn(GOTO, slow);
            this.to.visitLabel(fits);
            if (floor) {
                this.value(given[0]);
                this.invoke(TRIGGER, "weft$floor", "(Ljava/lang/Object;)Ljava/lang/Object;");
                return true;
            }
            if (simple) {
                this.constant(function, FUNCTION + "SimpleJavaFunction");
                this.number(given.length);
                for (int i = 0; i < 2; ++i) {
                    this.given(i < given.length ? given[i] : null);
                    final Object otherwise = i < given.length ? this.byDefault(wanted[i]) : null;
                    if (otherwise != null) {
                        this.constant(otherwise, OBJECT);
                        this.invoke(TRIGGER, "weft$orElse", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
                    }
                }
                this.invoke(TRIGGER, "weft$simple", "(L" + FUNCTION + "SimpleJavaFunction;ILjava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
                return true;
            }
            final int code = this.free++;
            this.constant(Tree.get(function, "trigger"), TRIGGER);
            this.to.visitMethodInsn(INVOKEVIRTUAL, TRIGGER, "weft$callable", "()L" + CODE + ";", false);
            this.to.visitInsn(DUP);
            this.to.visitVarInsn(ASTORE, code);
            this.to.visitJumpInsn(IFNULL, slow);
            this.to.visitVarInsn(ALOAD, code);
            this.constant(function, FUNCTION + "Function");
            for (int i = 0; i < MOST_PARAMETERS; ++i) {
                // the very same objects, as Skript hands them over. What is not there stays an unset variable
                this.given(i < given.length ? given[i] : null);
            }
            this.invoke(TRIGGER, "weft$call", "(L" + CODE + ";L" + FUNCTION + "Function;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
            return true;
        }

        private void given(final Object expression) {
            if (expression == null) {
                this.to.visitInsn(ACONST_NULL);
            } else {
                this.value(expression);
            }
        }

        private Object byDefault(final Object parameter) {
            return Writer.byDefault(Writer.this, parameter);
        }

        // --- conditions; each leaves 1 or 0

        private void truth(final Object condition) {
            ++Writer.this.known;
            final String name = Writer.this.simpleName(condition);
            if (name.equals("CompoundConditional")) {
                final String operator = Tree.get(condition, "operator").toString();
                final Object[] all = ((java.util.Collection<?>) Tree.get(condition, "componentConditionals")).toArray();
                if (all.length == 1 && !operator.equals("NOT")) {
                    this.truth(all[0]);
                    return;
                }
                if (operator.equals("AND") || operator.equals("OR")) {
                    final Label decided = new Label();
                    final Label done = new Label();
                    final boolean and = operator.equals("AND");
                    for (final Object one : all) {
                        this.truth(one);
                        this.to.visitJumpInsn(and ? IFEQ : IFNE, decided);
                    }
                    this.to.visitInsn(and ? ICONST_1 : ICONST_0);
                    this.to.visitJumpInsn(GOTO, done);
                    this.to.visitLabel(decided);
                    this.to.visitInsn(and ? ICONST_0 : ICONST_1);
                    this.to.visitLabel(done);
                    return;
                }
            } else if (Tree.extendsClass(condition.getClass(), "ch.njol.skript.lang.Condition")) {
                final boolean negated = Tree.is(condition, "negated");
                final ItemTest items = Writer.this.hands == null ? null : Writer.this.itemTests.computeIfAbsent(condition, c -> ItemTest.of(Writer.this, c, Writer.this.hands));
                if (items != null) {
                    this.value(items.player);
                    this.constant(items, ITEM_TEST);
                    this.to.visitVarInsn(ALOAD, EVENT_AT);
                    this.invoke(ITEM_TEST, "holds", "(Ljava/lang/Object;L" + ITEM_TEST + ";L" + EVENT + ";)Z");
                    return;
                }
                if (name.equals("CondCompare")) {
                    final Object third = Tree.get(condition, "third");
                    if (Writer.this.isOne(Tree.get(condition, "first")) && Writer.this.isOne(Tree.get(condition, "second")) && (third == null || Writer.this.isOne(third))) {
                        this.comparison(condition, third);
                        this.negate(negated);
                        this.check(condition);
                        return;
                    }
                } else if (name.equals("CondIsSet") && Writer.this.isOne(Tree.get(condition, "expr"))) {
                    final Label none = new Label();
                    final Label done = new Label();
                    this.value(Tree.get(condition, "expr"));
                    this.to.visitJumpInsn(IFNULL, none);
                    this.to.visitInsn(negated ? ICONST_0 : ICONST_1);
                    this.to.visitJumpInsn(GOTO, done);
                    this.to.visitLabel(none);
                    this.to.visitInsn(negated ? ICONST_1 : ICONST_0);
                    this.to.visitLabel(done);
                    this.check(condition);
                    return;
                } else if (Tree.extendsClass(condition.getClass(), "ch.njol.skript.conditions.base.PropertyCondition") && Writer.this.isOne(Tree.get(condition, "expr"))) {
                    this.value(Tree.get(condition, "expr"));
                    this.constant(condition, PROPERTY_CONDITION);
                    this.invoke(TRIGGER, "weft$holds", "(Ljava/lang/Object;L" + PROPERTY_CONDITION + ";)Z");
                    this.negate(negated);
                    this.check(condition);
                    return;
                }
                if (!this.moreHolds(condition)) {
                    this.askHolds(condition);
                }
                return;
            }
            --Writer.this.known;
            Writer.this.asBefore.merge(condition.getClass().getSimpleName(), 1, Integer::sum);
            final Elements.Uses uses = Writer.this.elements.of(condition);
            this.flush(uses);
            this.constant(condition, "org/skriptlang/skript/lang/condition/Conditional");
            this.to.visitVarInsn(ALOAD, EVENT_AT);
            this.to.visitMethodInsn(INVOKEINTERFACE, "org/skriptlang/skript/lang/condition/Conditional", "evaluate", "(Ljava/lang/Object;)Lch/njol/util/Kleenean;", true);
            this.to.visitMethodInsn(INVOKEVIRTUAL, "ch/njol/util/Kleenean", "isTrue", "()Z", false);
            this.reload(uses);
        }

        private void negate(final boolean negated) {
            if (negated) {
                this.to.visitInsn(ICONST_1);
                this.to.visitInsn(IXOR);
            }
        }

        private void comparison(final Object condition, final Object third) {
            final Label none = new Label();
            final Label done = new Label();
            final int first = this.free++;
            final int second = this.free++;
            this.value(Tree.get(condition, "first"));
            this.to.visitInsn(DUP);
            this.to.visitVarInsn(ASTORE, first);
            this.to.visitJumpInsn(IFNULL, none);
            this.value(Tree.get(condition, "second"));
            this.to.visitInsn(DUP);
            this.to.visitVarInsn(ASTORE, second);
            this.to.visitJumpInsn(IFNULL, none);
            if (third == null) {
                this.to.visitVarInsn(ALOAD, first);
                this.to.visitVarInsn(ALOAD, second);
            } else {
                final int last = this.free++;
                this.value(third);
                this.to.visitInsn(DUP);
                this.to.visitVarInsn(ASTORE, last);
                this.to.visitJumpInsn(IFNULL, none);
                this.to.visitVarInsn(ALOAD, first);
                this.to.visitVarInsn(ALOAD, second);
                this.to.visitVarInsn(ALOAD, last);
            }
            final Object comparator = Tree.get(condition, "comparator");
            final Object literal = third == null ? Writer.this.item(Tree.get(condition, "first"), Tree.get(condition, "second")) : null;
            if (literal != null) {
                this.to.visitInsn(POP);
                this.constant(new BlockTest(literal, Tree.get(condition, "relation"), comparator), BLOCK_TEST);
                this.invoke(TRIGGER, "weft$compares", "(Ljava/lang/Object;L" + BLOCK_TEST + ";)Z");
                this.to.visitJumpInsn(GOTO, done);
                this.to.visitLabel(none);
                this.to.visitInsn(ICONST_0);
                this.to.visitLabel(done);
                return;
            }
            this.constant(Tree.get(condition, "relation"), RELATION);
            if (comparator == null) {
                this.to.visitInsn(ACONST_NULL);
            } else {
                this.constant(comparator, COMPARATOR);
            }
            this.invoke(TRIGGER, third == null ? "weft$compares" : "weft$between",
                "(Ljava/lang/Object;Ljava/lang/Object;" + (third == null ? "" : "Ljava/lang/Object;") + "L" + RELATION + ";L" + COMPARATOR + ";)Z");
            this.to.visitJumpInsn(GOTO, done);
            this.to.visitLabel(none);
            this.to.visitInsn(ICONST_0);
            this.to.visitLabel(done);
        }

        // --- comparing with Skript's own way

        /** With -Dweft.verify=true: asks the part itself as well, if asking twice changes nothing. */
        private void check(final Object part) {
            if (!Weft.VERIFY || !Pure.is(part, Writer.this.skript)) {
                return;
            }
            // Skript may put a local variable where it looks for it; nothing is wrong with that
            this.map = true;
            this.flush(this.cell.values());
            this.to.visitInsn(DUP);
            final boolean condition = Tree.extendsClass(part.getClass(), "ch.njol.skript.lang.Condition");
            this.constant(part, condition ? LANG + "Condition" : EXPRESSION);
            this.to.visitVarInsn(ALOAD, EVENT_AT);
            this.invoke(TRIGGER, "weft$check", condition ? "(ZL" + LANG + "Condition;L" + EVENT + ";)V" : "(Ljava/lang/Object;L" + EXPRESSION + ";L" + EVENT + ";)V");
        }

        // --- small things

        @Override
        public MethodVisitor to() {
            return this.to;
        }

        @Override
        public int free() {
            return this.free++;
        }

        @Override
        public void event() {
            this.to.visitVarInsn(ALOAD, EVENT_AT);
        }

        private void invoke(final String owner, final String name, final String descriptor) {
            this.to.visitMethodInsn(INVOKESTATIC, owner, name, descriptor, false);
        }

        private void number(final int value) {
            if (value <= 5) {
                this.to.visitInsn(ICONST_0 + value);
            } else if (value <= Byte.MAX_VALUE) {
                this.to.visitIntInsn(BIPUSH, value);
            } else {
                this.to.visitIntInsn(SIPUSH, value);
            }
        }

        @Override
        public void constant(final Object value, final String type) {
            final int at = Writer.this.constantAt.computeIfAbsent(value, v -> {
                Writer.this.constants.add(v);
                return Writer.this.constants.size() - 1;
            });
            this.to.visitLdcInsn(new ConstantDynamic("_", type.startsWith("[") ? type : "L" + type + ";", CONSTANT, at));
        }
    }

    /** The value of a parameter that is not given, if it is written in Skript as it is. */
    static Object byDefault(final Writer writer, final Object parameter) {
        final Object value = parameter.getClass().getName().equals("ch.njol.skript.lang.function.Parameter") ? Tree.get(parameter, "def") : null;
        if (value == null) {
            return null;
        }
        return switch (writer.simpleName(value)) {
            case "SimpleLiteral", "ConvertedLiteral", "SimplifiedLiteral" -> literal(value);
            case "LiteralString" -> Tree.get(value, "simple");
            default -> null;
        };
    }

    /** An addon wants an event for each call of a function. Code that did not ask first would be thrown away at its first call, again and again. */
    private static boolean callsAreEvents(final ClassLoader skript) {
        try {
            return Class.forName("ch.njol.skript.lang.function.Functions", true, skript).getField("callFunctionEvents").getBoolean(null);
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** An operator by the name of its constant. */
    static Object operator(final ClassLoader skript, final String name) {
        try {
            return Class.forName("org.skriptlang.skript.lang.arithmetic.Operator", true, skript).getField(name).get(null);
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static String describe(final Object trigger) {
        final Object script = Tree.get(trigger, "script");
        final Object file = script == null ? null : Tree.call(Tree.call(script, "getConfig"), "getFileName");
        return file + ", line " + Tree.get(trigger, "line");
    }

}
