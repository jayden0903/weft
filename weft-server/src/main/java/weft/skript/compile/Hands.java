package weft.skript.compile;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import org.bukkit.event.Event;
import weft.skript.Changes;
import weft.skript.Name;

/** What {@link Still} needs of Skript itself, whose classes the server cannot name. There is one for every Skript that was loaded. */
final class Hands {

    private final MethodHandle read;
    private final MethodHandle changes;
    private final MethodHandle sameIsNothing;
    private final MethodHandle inTree;
    private final MethodHandle named;
    private final MethodHandle text;
    private final MethodHandle compares;
    private final MethodHandle comparesBlock;
    private final MethodHandle numbers;
    private final MethodHandle convert;
    private final MethodHandle holds;
    private final MethodHandle calculate;
    private final MethodHandle orDefault;
    private final MethodHandle sum;
    private final MethodHandle simple;
    private final MethodHandle looped;
    private final MethodHandle start;
    private final MethodHandle end;
    private final MethodHandle isFunction;
    private final MethodHandle functionEvents;
    private final MethodHandle check;
    private final MethodHandle settings;

    Hands(final MethodHandles.Lookup lookup) throws ReflectiveOperationException {
        final ClassLoader skript = lookup.lookupClass().getClassLoader();
        final Class<?> trigger = lookup.lookupClass();
        final Class<?> variables = Class.forName("ch.njol.skript.variables.Variables", true, skript);
        final Class<?> string = Class.forName("ch.njol.skript.lang.VariableString", true, skript);
        final Class<?> loop = Class.forName("ch.njol.skript.sections.SecLoop", true, skript);
        final Class<?> chain = Class.forName("ch.njol.skript.expressions.arithmetic.ArithmeticChain", true, skript);
        final Class<?> reference = Class.forName("org.skriptlang.skript.common.function.FunctionReference", true, skript);
        final Class<?> relation = Class.forName("org.skriptlang.skript.lang.comparator.Relation", true, skript);
        final Class<?> comparator = Class.forName("org.skriptlang.skript.lang.comparator.Comparator", true, skript);
        final Class<?> converter = Class.forName("org.skriptlang.skript.lang.converter.Converter", true, skript);
        final Class<?> condition = Class.forName("ch.njol.skript.conditions.base.PropertyCondition", true, skript);
        final Class<?> function = Class.forName("ch.njol.skript.lang.function.SimpleJavaFunction", true, skript);
        final Class<?> mode = Class.forName("ch.njol.skript.util.StringMode", true, skript);
        final Class<?> operator = Class.forName("org.skriptlang.skript.lang.arithmetic.Operator", true, skript);
        final Class<Object> object = Object.class;
        this.read = general(lookup.findStatic(variables, "weft$get", MethodType.methodType(object, Name.class, Event.class, boolean.class)));
        this.changes = general(lookup.findStatic(variables, "weft$changes", MethodType.methodType(Changes.class, Name.class)));
        this.sameIsNothing = general(lookup.findStatic(variables, "weft$sameIsNothing", MethodType.methodType(boolean.class)));
        this.inTree = general(lookup.findStatic(variables, "weft$inTree", MethodType.methodType(boolean.class, Name.class, object)));
        this.named = general(lookup.findVirtual(string, "weft$named", MethodType.methodType(Name.class, object)));
        this.text = general(lookup.findStatic(trigger, "weft$text", MethodType.methodType(String.class, object, mode)));
        this.compares = general(lookup.findStatic(trigger, "weft$compares", MethodType.methodType(boolean.class, object, object, relation, comparator)));
        this.comparesBlock = general(lookup.findStatic(trigger, "weft$compares", MethodType.methodType(boolean.class, object, BlockTest.class)));
        this.numbers = general(lookup.findStatic(trigger, "weft$comparesNumbers", MethodType.methodType(boolean.class, comparator)));
        this.convert = general(lookup.findStatic(trigger, "weft$convert", MethodType.methodType(object, object, converter)));
        this.holds = general(lookup.findStatic(trigger, "weft$holds", MethodType.methodType(boolean.class, object, condition)));
        this.calculate = general(lookup.findVirtual(chain, "weft$of", MethodType.methodType(object, object, object)));
        this.orDefault = general(lookup.findStatic(trigger, "weft$orDefault", MethodType.methodType(object, object, Class.class)));
        this.sum = general(lookup.findStatic(trigger, "weft$sum", MethodType.methodType(object, object, object, operator)));
        this.simple = general(lookup.findStatic(trigger, "weft$simple", MethodType.methodType(object, function, int.class, object, object)));
        this.looped = general(lookup.findStatic(trigger, "weft$looped", MethodType.methodType(object, object, boolean.class)));
        this.start = general(lookup.findVirtual(loop, "weft$start", MethodType.methodType(LoopRun.class, Event.class)));
        this.end = general(lookup.findVirtual(loop, "weft$end", MethodType.methodType(void.class, LoopRun.class)));
        this.functionEvents = lookup.findStaticGetter(Class.forName("ch.njol.skript.lang.function.Functions", true, skript), "callFunctionEvents", boolean.class);
        this.check = general(lookup.findVirtual(Class.forName("ch.njol.skript.lang.Condition", true, skript), "check", MethodType.methodType(boolean.class, Event.class)));
        this.settings = general(lookup.findStatic(trigger, "weft$settings", MethodType.methodType(int.class)));
        this.isFunction = general(lookup.findVirtual(reference, "weft$is", MethodType.methodType(boolean.class, object)));
    }

    /** With Object in the place of every class of Skript. */
    private static MethodHandle general(final MethodHandle handle) {
        final MethodType type = handle.type();
        MethodType wanted = type;
        for (int i = 0; i < type.parameterCount(); ++i) {
            final Class<?> parameter = type.parameterType(i);
            if (!parameter.isPrimitive() && parameter.getClassLoader() != Hands.class.getClassLoader() && parameter != Class.class && parameter != Event.class) {
                wanted = wanted.changeParameterType(i, Object.class);
            }
        }
        return handle.asType(wanted);
    }

    private static RuntimeException failed(final Throwable thrown) {
        if (thrown instanceof final RuntimeException exception) {
            return exception;
        }
        if (thrown instanceof final Error error) {
            throw error;
        }
        return new IllegalStateException(thrown);
    }

    Object read(final Name name) {
        try {
            return (Object) this.read.invokeExact(name, (Event) null, false);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    Changes changes(final Name name) {
        try {
            return (Changes) this.changes.invokeExact(name);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    boolean sameIsNothing() {
        try {
            return (boolean) this.sameIsNothing.invokeExact();
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    /** Whether the list that the variable is in has this value for it as well. */
    boolean inTree(final Name name, final Object value) {
        try {
            return (boolean) this.inTree.invokeExact(name, value);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    Name named(final Object string, final Object value) {
        try {
            return (Name) this.named.invokeExact(string, value);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    String text(final Object value, final Object mode) {
        try {
            return (String) this.text.invokeExact(value, mode);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    boolean compares(final Object first, final Object second, final Object relation, final Object comparator) {
        try {
            return (boolean) this.compares.invokeExact(first, second, relation, comparator);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    boolean compares(final Object block, final BlockTest test) {
        try {
            return (boolean) this.comparesBlock.invokeExact(block, test);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    /** Whether two numbers are compared by Skript's own rule here. */
    boolean comparesNumbers(final Object comparator) {
        try {
            return (boolean) this.numbers.invokeExact(comparator);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    Object convert(final Object value, final Object converter) {
        try {
            return (Object) this.convert.invokeExact(value, converter);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    boolean holds(final Object value, final Object condition) {
        try {
            return (boolean) this.holds.invokeExact(value, condition);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    Object calculate(final Object chain, final Object first, final Object second) {
        try {
            return (Object) this.calculate.invokeExact(chain, first, second);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    Object orDefault(final Object value, final Class<?> type) {
        try {
            return (Object) this.orDefault.invokeExact(value, (Class) type);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    Object sum(final Object before, final Object change, final Object operator) {
        try {
            return (Object) this.sum.invokeExact(before, change, operator);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    Object simple(final Object function, final int count, final Object first, final Object second) {
        try {
            return (Object) this.simple.invokeExact(function, count, first, second);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    Object looped(final Object value, final boolean index) {
        try {
            return (Object) this.looped.invokeExact(value, index);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    LoopRun start(final Object loop, final Event event) {
        try {
            return (LoopRun) this.start.invokeExact(loop, event);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    void end(final Object loop, final LoopRun run) {
        try {
            this.end.invokeExact(loop, run);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    /** What Skript itself makes of a condition. */
    boolean check(final Object condition, final Event event) {
        try {
            return (boolean) this.check.invokeExact(condition, event);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    /** The settings that decide how texts are compared and numbers become texts, as a number that is not below zero. It is odd if the case of names of variables does not matter. */
    int settings() {
        try {
            return (int) this.settings.invokeExact();
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    /** Whether somebody wants to hear of every call of a function. */
    boolean functionEvents() {
        try {
            return (boolean) this.functionEvents.invokeExact();
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    boolean isFunction(final Object reference, final Object function) {
        try {
            return (boolean) this.isFunction.invokeExact(reference, function);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }
}
