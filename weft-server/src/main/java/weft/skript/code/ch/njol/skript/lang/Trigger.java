package weft.skript.code.ch.njol.skript.lang;

import java.io.File;
import java.lang.invoke.MethodHandles;
import net.minecraft.world.level.block.state.BlockState;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.block.CraftBlock;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.inventory.ItemStack;
import weft.Verify;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.Name;
import weft.skript.SkriptPatches;
import weft.skript.compile.Answers;
import weft.skript.compile.BlockTest;
import weft.skript.compile.Code;
import weft.skript.compile.Compiler;
import weft.skript.compile.Still;
import weft.skript.code.ch.njol.skript.Skript;
import weft.skript.code.ch.njol.skript.SkriptConfig;
import weft.skript.code.ch.njol.skript.classes.Changer.ChangeMode;
import weft.skript.code.ch.njol.skript.conditions.base.PropertyCondition;
import weft.skript.code.ch.njol.skript.entity.EntityData;
import weft.skript.code.ch.njol.skript.lang.function.Function;
import weft.skript.code.ch.njol.skript.lang.function.FunctionEvent;
import weft.skript.code.ch.njol.skript.lang.function.SimpleJavaFunction;
import weft.skript.code.ch.njol.skript.registrations.Classes;
import weft.skript.code.ch.njol.skript.structures.StructVariables.DefaultVariables;
import weft.skript.code.ch.njol.skript.util.StringMode;
import weft.skript.code.ch.njol.skript.util.slot.Slot;
import weft.skript.code.ch.njol.skript.variables.Variables;
import weft.skript.code.ch.njol.util.Math2;
import weft.skript.code.org.skriptlang.skript.common.function.FunctionReference;
import weft.skript.code.org.skriptlang.skript.lang.arithmetic.Arithmetics;
import weft.skript.code.org.skriptlang.skript.lang.arithmetic.Operation;
import weft.skript.code.org.skriptlang.skript.lang.arithmetic.OperationInfo;
import weft.skript.code.org.skriptlang.skript.lang.arithmetic.Operator;
import weft.skript.code.org.skriptlang.skript.lang.comparator.Comparator;
import weft.skript.code.org.skriptlang.skript.lang.comparator.Comparators;
import weft.skript.code.org.skriptlang.skript.lang.comparator.Relation;
import weft.skript.code.org.skriptlang.skript.lang.converter.Converter;
import weft.skript.code.org.skriptlang.skript.lang.converter.Converters;
import weft.skript.code.org.skriptlang.skript.lang.script.Script;
import weft.skript.code.org.skriptlang.skript.lang.util.Cyclical;

/** Runs as Java code after a while, see {@link weft.skript.compile.Writer}. The static methods are what that code calls. */
public class Trigger extends TriggerSection {

    private Script script;

    @Add
    private Code weft$code;
    /** For the trigger of an event that comes all the time: knows when it would do nothing. Held here so that it goes with the trigger. */
    @Add
    private Still weft$still;
    /** Runs until it is worth it; below zero if it stays as it is. */
    @Add
    private int weft$runs;

    /** How long those took, with everything that they called. */
    @Add
    private long weft$nanos;

    private native boolean weft$execute(Event event);

    public native SkriptEvent getEvent();

    public native String getDebugLabel();

    @Replace
    public boolean execute(final Event event) {
        final int runs = this.weft$runs;
        if (runs >= 0 && Compiler.isDue(runs, this.weft$nanos)) {
            this.weft$runs = Integer.MIN_VALUE;
            Compiler.request(this);
        }
        final Code code = this.weft$code;
        if (code != null && SkriptPatches.COMPILED.on() && this.weft$fits(code)) {
            return code.run(event);
        }
        if (this.weft$runs < 0 || !Code.isMain()) {
            return this.weft$execute(event);
        }
        // one with loops over all players takes long and does not run often
        final long start = System.nanoTime();
        final boolean result = this.weft$execute(event);
        this.weft$nanos += System.nanoTime() - start;
        if (this.weft$runs >= 0) {
            ++this.weft$runs;
        }
        return result;
    }

    @Add
    private boolean weft$fits(final Code code) {
        if (code.insensitive != Variables.caseInsensitiveVariables) {
            this.weft$again();
            return false;
        }
        return Code.isMain() && !Skript.debug() && (this.script == null || this.script.getData(DefaultVariables.class) == null);
    }

    /** The code for a call from other code, null if there is none that fits. */
    @Add
    public Code weft$callable() {
        final Code code = this.weft$code;
        return code != null && code.callable() && this.weft$fits(code) ? code : null;
    }

    /** What the code was made for is not true any more. */
    @Add
    public void weft$again() {
        this.weft$code = null;
        this.weft$still = null;
        this.weft$runs = 0;
        this.weft$nanos = 0L;
    }

    @Add
    public static MethodHandles.Lookup weft$lookup() {
        return MethodHandles.lookup();
    }

    // --- running

    /** What TriggerItem.walk does with an exception. */
    @Add
    static void weft$failed(final Throwable thrown, final Trigger trigger, final Object[] items, final int at) throws Throwable {
        if (thrown instanceof StackOverflowError) {
            final File file = trigger.script == null ? null : trigger.script.getConfig().getFile();
            Skript.adminBroadcast("<red>The script '<gold>" + (file == null ? "<unknown>" : file.getName()) + "<red>' infinitely (or excessively) repeated itself!");
        } else if (thrown instanceof Exception) {
            if (thrown.getStackTrace().length != 0) {
                Skript.exception(thrown, (TriggerItem) items[at]);
            }
        } else {
            Skript.markErrored();
            throw thrown;
        }
    }

    // --- with -Dweft.verify=true: what the code has worked out against Skript's own way

    @Add
    static void weft$check(final Object value, final Expression<?> expression, final Event event) {
        final Object[] values = expression.getArray(event);
        final Object own = values.length == 0 ? null : values[0];
        Verify.check("skript.code", values.length <= 1 && (own == value || own != null && value != null && own.getClass() == value.getClass()
            && (own.equals(value) || weft$shown(own).equals(weft$shown(value)) || weft$isNew(own))), () -> expression + ": " + value + ", Skript has " + own);
    }

    @Add
    private static String weft$shown(final Object value) {
        return value.toString().replaceAll("@[0-9a-f]+", "@");
    }

    /** Made anew each time, and without a way to compare two of them. */
    @Add
    private static boolean weft$isNew(final Object value) {
        try {
            return value.getClass().getMethod("equals", Object.class).getDeclaringClass() == Object.class;
        } catch (final NoSuchMethodException e) {
            return false;
        }
    }

    @Add
    static void weft$check(final boolean value, final Condition condition, final Event event) {
        final boolean own = condition.check(event);
        Verify.check("skript.code", own == value, () -> condition + ": " + value);
    }

    // --- values: one or null for none

    @Add
    static Object weft$one(final Object[] values) {
        if (values.length > 1 && Weft.VERIFY) {
            Verify.check("skript.code", false, () -> values.length + " values in place of one, " + values.getClass());
        }
        return values.length == 0 ? null : values[0];
    }

    @Add
    static Object weft$read(final Name name, final Event event, final boolean local) {
        if (name.list) {
            return null;
        }
        final Object value = Variables.weft$get(name, event, local);
        return value instanceof Player ? Variable.convertIfOldPlayer(name.shown, local, event, value) : value;
    }

    /** The same player for a local variable that is not in the map. */
    @Add
    static Object weft$player(final Object value) {
        if (value instanceof final Player player && SkriptConfig.enablePlayerVariableFix.value() && !player.isValid() && player.isOnline()) {
            return Bukkit.getPlayer(player.getUniqueId());
        }
        return value;
    }

    /** What a variable is given. */
    @Add
    static Object weft$copy(final Object value) {
        if (value instanceof final Slot slot) {
            final ItemStack item = slot.getItem();
            return item == null ? null : item.clone();
        }
        return Classes.weft$clone(value);
    }

    @Add
    static Object weft$typed(final Object value, final Class<?>[] types) {
        if (value == null) {
            return null;
        }
        for (final Class<?> type : types) {
            if (type.isInstance(value)) {
                return value;
            }
        }
        return Converters.convert(value, types);
    }

    @Add
    @SuppressWarnings("unchecked")
    static Object weft$convert(final Object value, final Converter<?, ?> converter) {
        return value == null ? null : ((Converter<Object, Object>) converter).convert(value);
    }

    @Add
    static Object weft$entity(final Object value, final EntityData<?> type) {
        return value == null || type.isInstance((Entity) value) ? value : null;
    }

    @Add
    static Object weft$looped(final Object value, final boolean index) {
        if (value == null) {
            return null;
        }
        final KeyedValue<?> keyed = (KeyedValue<?>) value;
        return index ? keyed.key() : keyed.value();
    }

    @Add
    static String weft$text(final Object value, final StringMode mode) {
        return value == null ? Classes.toString(new Object[0], true, mode) : Classes.toString(value, mode);
    }

    @Add
    static Object weft$orDefault(final Object value, final Class<?> type) {
        return value == null ? Arithmetics.getDefaultValue(type) : value;
    }

    @Add
    static Object weft$orElse(final Object value, final Object otherwise) {
        return value == null ? otherwise : value;
    }

    /** {@link Code#SAME} if nothing is to be set, {@link Code#OTHER} if the value is of a type that changes itself. */
    @Add
    @SuppressWarnings("unchecked")
    static Object weft$sum(final Object before, final Object change, final Operator operator) {
        final Class<?> type = before == null ? change.getClass() : before.getClass();
        final OperationInfo<?, ?, ?> info = Arithmetics.getOperationInfo(operator, type, change.getClass());
        if (info == null) {
            return before == null || !Arithmetics.getOperations(operator, type).isEmpty() ? Code.SAME : Code.OTHER;
        }
        final Object value = before == null ? Arithmetics.getDefaultValue(info.left()) : before;
        return value == null ? Code.SAME : ((Operation<Object, Object, Object>) info.operation()).calculate(value, change);
    }

    // --- conditions

    @Add
    @SuppressWarnings("unchecked")
    static boolean weft$holds(final Object value, final PropertyCondition<?> condition) {
        return value != null && ((PropertyCondition<Object>) condition).check(value);
    }

    /** What Skript compares two numbers with, null if that is not the one that is known here. */
    @Add
    private static Comparator<?, ?> weft$numbers;

    /** The same for two texts. */
    @Add
    private static Comparator<?, ?> weft$texts;

    @Add
    private static boolean weft$looked;

    @Add
    private static void weft$look() {
        final Comparator<?, ?> numbers = Comparators.getComparator(Long.class, Long.class);
        if (numbers != null && numbers.getClass().getName().equals("ch.njol.skript.classes.data.DefaultComparators$1") && Comparators.getComparator(Long.class, Double.class) == numbers
            && Comparators.getComparator(Double.class, Long.class) == numbers && Comparators.getComparator(Double.class, Double.class) == numbers) {
            weft$numbers = numbers;
        }
        final Comparator<?, ?> texts = Comparators.getComparator(String.class, String.class);
        if (texts != null && texts.getClass().getName().equals("ch.njol.skript.classes.data.DefaultComparators$21")) {
            weft$texts = texts;
        }
        weft$looked = true;
    }

    @Add
    @SuppressWarnings("unchecked")
    private static boolean weft$is(final Relation relation, final Object first, final Object second, final Comparator<?, ?> comparator) {
        if (comparator == null && first == second) {
            return relation.isImpliedBy(Relation.EQUAL);
        }
        if (!weft$looked) {
            weft$look();
        }
        final Class<?> type = first.getClass();
        final Class<?> other = second.getClass();
        final Relation known;
        if ((type == Long.class || type == Double.class) && (other == Long.class || other == Double.class) && weft$numbers != null && (comparator == null || comparator == weft$numbers)) {
            known = weft$ofNumbers((Number) first, (Number) second);
        } else if (type == String.class && other == String.class && weft$texts != null && (comparator == null || comparator == weft$texts)) {
            // the same but for the case is left to Skript, which has a setting for it
            known = first.equals(second) ? Relation.EQUAL : ((String) first).length() != ((String) second).length() ? Relation.NOT_EQUAL : null;
        } else {
            known = null;
        }
        if (known != null) {
            if (Weft.VERIFY) {
                Verify.check("skript.compare", known == Comparators.compare(first, second) || first == second, () -> first + ", " + second + ": " + known);
            }
            return relation.isImpliedBy(known);
        }
        return relation.isImpliedBy(comparator == null ? Comparators.compare(first, second) : ((Comparator<Object, Object>) comparator).compare(first, second));
    }

    @Add
    private static Relation weft$ofNumbers(final Number first, final Number second) {
        if (first instanceof Long && second instanceof Long) {
            final long difference = first.longValue() - second.longValue();
            return difference == 0L ? Relation.EQUAL : difference > 0L ? Relation.GREATER : Relation.SMALLER;
        }
        final double one = first.doubleValue();
        final double two = second.doubleValue();
        if (one != one || two != two) {
            return Relation.SMALLER;
        }
        final double difference = one - two;
        if (Double.isInfinite(one) || Double.isInfinite(two)) {
            return one > two ? Relation.GREATER : one < two ? Relation.SMALLER : Relation.EQUAL;
        }
        return Math.abs(difference) < 1e-10 ? Relation.EQUAL : difference > 0 ? Relation.GREATER : Relation.SMALLER;
    }

    /** See {@link weft.skript.compile.Hands#settings}. */
    @Add
    static int weft$settings() {
        return (SkriptConfig.numberAccuracy.value() & 0xFFFF) << 2 | (SkriptConfig.caseSensitive.value() ? 2 : 0) | (Variables.caseInsensitiveVariables ? 1 : 0);
    }

    /** Whether {@link #weft$ofNumbers} is what two numbers are compared with. */
    @Add
    static boolean weft$comparesNumbers(final Comparator<?, ?> comparator) {
        if (!weft$looked) {
            weft$look();
        }
        return weft$numbers != null && (comparator == null || comparator == weft$numbers);
    }

    @Add
    static boolean weft$compares(final Object first, final Object second, final Relation relation, final Comparator<?, ?> comparator) {
        return weft$is(relation, first, second, comparator);
    }

    /** What is left of a line that changes something, when the one new value is there. It is no variable that is changed. */
    @Add
    static void weft$change(final Object value, final Expression<?> changed, final Class<?> type, final ChangeMode mode, final Event event) {
        if (value == null) {
            if (mode == ChangeMode.SET && changed.acceptChange(ChangeMode.DELETE) != null) {
                changed.change(event, null, ChangeMode.DELETE);
            }
            return;
        }
        final Object[] by = (Object[]) java.lang.reflect.Array.newInstance(type, 1);
        by[0] = value;
        changed.change(event, by, mode);
    }

    /** The same for something that is a block most of the time. */
    @Add
    static boolean weft$compares(final Object first, final BlockTest test) {
        final BlockState state = first.getClass() == CraftBlock.class && SkriptPatches.BLOCKS.on() ? ((CraftBlock) first).getNMS() : null;
        final int known = state == null ? -1 : test.known(state);
        if (known >= 0 && !Weft.VERIFY) {
            return known == 1;
        }
        final boolean answer = weft$is((Relation) test.relation, first, test.with, (Comparator<?, ?>) test.comparator);
        if (known >= 0) {
            Verify.check("skript.blocks", answer == (known == 1), () -> state + " is " + test.with + ": " + answer);
        } else if (state != null) {
            test.keep(state, answer);
        }
        return answer;
    }

    @Add
    static boolean weft$between(final Object value, final Object one, final Object other, final Relation relation, final Comparator<?, ?> comparator) {
        final boolean between;
        if (value instanceof Cyclical && one instanceof Cyclical && other instanceof Cyclical) {
            if (weft$is(Relation.GREATER_OR_EQUAL, one, other, comparator)) {
                between = weft$is(Relation.GREATER_OR_EQUAL, value, one, comparator) || weft$is(Relation.SMALLER_OR_EQUAL, value, other, comparator);
            } else {
                between = weft$is(Relation.GREATER_OR_EQUAL, value, one, comparator) && weft$is(Relation.SMALLER_OR_EQUAL, value, other, comparator);
            }
        } else {
            between = weft$is(Relation.GREATER_OR_EQUAL, value, one, comparator) && weft$is(Relation.SMALLER_OR_EQUAL, value, other, comparator)
                || weft$is(Relation.GREATER_OR_EQUAL, value, other, comparator) && weft$is(Relation.SMALLER_OR_EQUAL, value, one, comparator);
        }
        return relation == Relation.NOT_EQUAL ^ between;
    }

    // --- functions

    /** Calls the code of a function of a script, the way ScriptFunction and FunctionReference do. */
    @Add
    static Object weft$call(final Code code, final Function<?> function, final Object first, final Object second, final Object third, final Object fourth) {
        final Answers answers = code.answers;
        if (answers == null || !SkriptPatches.ANSWERS.on()) {
            return code.call(new FunctionEvent<>(function), first, second, third, fourth);
        }
        for (int i = 0; i < answers.references.length; ++i) {
            if (!((FunctionReference<?>) answers.references[i]).weft$is(answers.functions[i])) {
                return code.call(new FunctionEvent<>(function), first, second, third, fourth);
            }
        }
        final Object known = answers.get(first, second, third, fourth, SkriptConfig.numberAccuracy.value(), SkriptConfig.caseSensitive.value());
        if (known != null && !Weft.VERIFY) {
            return known;
        }
        final int at = answers.at();
        final Object answer = code.call(new FunctionEvent<>(function), first, second, third, fourth);
        if (known == null) {
            answers.keep(at, first, second, third, fourth, answer);
        } else {
            Verify.check("skript.answers", known.equals(answer), () -> function + ": " + known + ", now " + answer);
        }
        return answer;
    }

    /** One of the functions that Skript brings, of the simple kind. */
    @Add
    static Object weft$simple(final SimpleJavaFunction<?> function, final int count, final Object first, final Object second) {
        if (first == null || count > 1 && second == null) {
            return null;
        }
        final Object[] values = function.executeSimple(count > 1 ? new Object[][]{{first}, {second}} : new Object[][]{{first}});
        return values == null || values.length == 0 ? null : values[0];
    }

    /** Skript's own floor(). */
    @Add
    static Object weft$floor(final Object value) {
        if (value == null || value instanceof Long) {
            return value;
        }
        return Math2.floor(((Number) value).doubleValue());
    }
}
