package weft.skript.compile;

import java.util.Objects;
import java.util.function.DoublePredicate;
import org.bukkit.entity.Player;
import weft.skript.Name;

/** A value, a condition or a line of a script the way {@link Sight} looks at it. Made by {@link Parts}. */
abstract class Part {

    /** A value of Skript, null for none, or one of those that only a look has. */
    abstract Object of(Sight sight);

    /** For a condition. */
    boolean holds(final Sight sight) {
        throw Sight.STOP;
    }

    /** Whether there is a value. */
    boolean isSet(final Sight sight) {
        return this.of(sight) != null;
    }

    /** Ends the look. */
    static final Part UNKNOWN = new Part() {
        @Override
        Object of(final Sight sight) {
            throw Sight.STOP;
        }
    };

    static final class Constant extends Part {
        private final Object value;

        Constant(final Object value) {
            this.value = value;
        }

        @Override
        Object of(final Sight sight) {
            return this.value;
        }
    }

    /** The player that it is all about. */
    static final class Subject extends Part {
        @Override
        Object of(final Sight sight) {
            return sight.subject;
        }
    }

    /** What the loop is at, for a loop that the look runs itself. */
    static final class Looped extends Part {
        private final int loop;
        private final boolean previous;
        private final boolean keyed;
        private final boolean index;

        /** @param loop which one of those that the look runs itself */
        Looped(final int loop, final boolean previous, final boolean keyed, final boolean index) {
            this.loop = loop;
            this.previous = previous;
            this.keyed = keyed;
            this.index = index;
        }

        @Override
        Object of(final Sight sight) {
            final LoopRun run = sight.runs[this.loop];
            if (run == null) {
                throw Sight.STOP;
            }
            final Object value = this.previous ? run.previous : run.current;
            final Object found = this.keyed ? sight.hands.looped(value, this.index) : value;
            return found == null ? null : sight.exact(found);
        }
    }

    /** A local variable. */
    static final class Local extends Part {
        final int at;
        private final Class<?>[] types;

        Local(final int at, final Class<?>[] types) {
            this.at = at;
            this.types = types;
        }

        @Override
        Object of(final Sight sight) {
            if (sight.written != null && !sight.written[this.at]) {
                // what is left of the player before
                throw Sight.STOP;
            }
            return typed(sight.locals[this.at], this.types, sight);
        }

        void set(final Sight sight, final Object value) {
            sight.locals[this.at] = value;
            if (sight.written != null) {
                sight.written[this.at] = true;
            }
        }
    }

    private static Object typed(final Object value, final Class<?>[] types, final Sight sight) {
        if (value == null) {
            return null;
        }
        final Class<?> own = value instanceof final Moving moving ? moving.isFloat() ? Float.class : Double.class : value instanceof Sight.Gap ? Double.class : value instanceof Sight.Far || value == Sight.HERE ? org.bukkit.Location.class
            : value instanceof Sight.Spot ? org.bukkit.block.Block.class : value.getClass();
        for (final Class<?> type : types) {
            if (type.isAssignableFrom(own)) {
                return value;
            }
        }
        if (value == sight.subject && types.length == 1 && types[0] == org.bukkit.Location.class) {
            return Sight.HERE;
        }
        throw Sight.STOP;
    }

    /** A global variable. */
    static final class Global extends Part {
        final Title title;
        private final Class<?>[] types;

        Global(final Title title, final Class<?>[] types) {
            this.title = title;
            this.types = types;
        }

        @Override
        Object of(final Sight sight) {
            return typed(sight.read(this.title.name(sight), false), this.types, sight);
        }

        @Override
        boolean isSet(final Sight sight) {
            for (final Class<?> type : this.types) {
                if (type == Object.class) {
                    return sight.read(this.title.name(sight), true) != null;
                }
            }
            return this.of(sight) != null;
        }
    }

    /** The name of a variable. */
    static final class Title {
        private final Name only;
        private final Object string;
        private final Part value;
        private final Part whole;
        private final boolean insensitive;

        /** @param value the only thing between percent signs, or null and whole is all of it */
        Title(final Name only, final Object string, final Part value, final Part whole, final boolean insensitive) {
            this.only = only;
            this.string = string;
            this.value = value;
            this.whole = whole;
            this.insensitive = insensitive;
        }

        Name name(final Sight sight) {
            final Name name = this.only != null ? this.only : this.value != null ? sight.hands.named(this.string, sight.exact(this.value.of(sight)))
                : new Name((String) this.whole.of(sight), this.insensitive);
            if (!name.single && !name.list) {
                throw Sight.STOP;
            }
            return name;
        }
    }

    /** Texts put together. */
    static final class Join extends Part {
        private final Object[] parts;
        private final Object mode;

        /** @param parts texts and parts */
        Join(final Object[] parts, final Object mode) {
            this.parts = parts;
            this.mode = mode;
        }

        @Override
        Object of(final Sight sight) {
            final StringBuilder out = new StringBuilder();
            for (final Object part : this.parts) {
                if (part instanceof final Part value) {
                    final Object found = value.of(sight);
                    if (found instanceof final World world) {
                        out.append(sight.hands.text(world.world, this.mode));
                        continue;
                    }
                    final Object exact = sight.exact(found);
                    if (exact instanceof Player) {
                        // has a name that others can change
                        throw Sight.STOP;
                    }
                    out.append(sight.hands.text(exact, this.mode));
                } else {
                    out.append(part);
                }
            }
            return out.toString();
        }
    }

    /** The world of the player. It stays the same as long as there is a {@link Note}. */
    record World(Object world) {
    }

    static final class WorldOf extends Part {
        private final Part of;

        WorldOf(final Part of) {
            this.of = of;
        }

        @Override
        Object of(final Sight sight) {
            final Object value = this.of.of(sight);
            if (value != Sight.HERE && value != sight.subject) {
                throw Sight.STOP;
            }
            return new World(sight.player.level().getWorld());
        }
    }

    /** The place of the player. */
    static final class Place extends Part {
        private final Part of;

        Place(final Part of) {
            this.of = of;
        }

        @Override
        Object of(final Sight sight) {
            final Object value = this.of.of(sight);
            if (value == sight.subject) {
                return Sight.HERE;
            }
            if (value == null || value == Sight.HERE || value instanceof Sight.Far) {
                return value;
            }
            throw Sight.STOP;
        }
    }

    /** One of the numbers of the place, or of where the player looks. */
    static final class Coordinate extends Part {
        private final Part of;
        private final Moving number;

        Coordinate(final Part of, final int probe) {
            this.of = of;
            this.number = new Moving(probe);
        }

        @Override
        Object of(final Sight sight) {
            final Object value = this.of.of(sight);
            if (value == Sight.HERE || value == sight.subject) {
                return this.number;
            }
            throw Sight.STOP;
        }
    }

    /** The UUID of the player. */
    static final class Id extends Part {
        private final Part of;

        Id(final Part of) {
            this.of = of;
        }

        @Override
        Object of(final Sight sight) {
            if (this.of.of(sight) != sight.subject) {
                throw Sight.STOP;
            }
            return sight.subject.getUniqueId();
        }
    }

    /** The distance between two places. */
    static final class Distance extends Part {
        private final Part first;
        private final Part second;

        Distance(final Part first, final Part second) {
            this.first = first;
            this.second = second;
        }

        @Override
        Object of(final Sight sight) {
            final Object one = this.first.of(sight);
            final Object other = this.second.of(sight);
            if (one == null || other == null) {
                return null;
            }
            if (one == Sight.HERE && other instanceof final Sight.Far far) {
                return new Sight.Gap(far.place());
            }
            if (other == Sight.HERE && one instanceof final Sight.Far far) {
                return new Sight.Gap(far.place());
            }
            throw Sight.STOP;
        }
    }

    /** The block at a fixed distance from the place. */
    static final class BlockNear extends Part {
        private final Part of;
        private final double dx;
        private final double dy;
        private final double dz;

        BlockNear(final Part of, final double dx, final double dy, final double dz) {
            this.of = of;
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
        }

        @Override
        Object of(final Sight sight) {
            if (this.of.of(sight) != Sight.HERE) {
                throw Sight.STOP;
            }
            return sight.block(this.dx, this.dy, this.dz);
        }
    }

    static final class Default extends Part {
        private final Part value;
        private final Part otherwise;

        Default(final Part value, final Part otherwise) {
            this.value = value;
            this.otherwise = otherwise;
        }

        @Override
        Object of(final Sight sight) {
            final Object value = this.value.of(sight);
            return value == null ? this.otherwise.of(sight) : value;
        }
    }

    static final class Choice extends Part {
        private final Part condition;
        private final Part first;
        private final Part second;

        Choice(final Part condition, final Part first, final Part second) {
            this.condition = condition;
            this.first = first;
            this.second = second;
        }

        @Override
        Object of(final Sight sight) {
            return (this.condition.holds(sight) ? this.first : this.second).of(sight);
        }
    }

    /** An operand, with what Skript takes for one that is not there. */
    static final class Operand extends Part {
        private final Part value;
        private final Class<?> type;

        Operand(final Part value, final Class<?> type) {
            this.value = value;
            this.type = type;
        }

        @Override
        Object of(final Sight sight) {
            final Object value = this.value.of(sight);
            return value == null ? sight.hands.orDefault(null, this.type) : value;
        }
    }

    static final class Calculation extends Part {
        private final Object chain;
        private final Part left;
        private final Part right;
        private final boolean leftIsChain;
        /** ADDITION, SUBTRACTION, MULTIPLICATION or DIVISION of numbers as Skript does it, else something else. */
        private final String operator;

        Calculation(final Object chain, final Part left, final Part right, final boolean leftIsChain, final String operator) {
            this.chain = chain;
            this.left = left;
            this.right = right;
            this.leftIsChain = leftIsChain;
            this.operator = operator;
        }

        @Override
        Object of(final Sight sight) {
            final Object first = this.left.of(sight);
            if (first == null && this.leftIsChain) {
                return null;
            }
            final Object second = this.right.of(sight);
            if (first instanceof final Moving moving && isNumber(second)) {
                final double number = ((Number) second).doubleValue();
                final Moving result = switch (this.operator) {
                    case "ADDITION" -> moving.then(Moving.Step.PLUS, number);
                    case "SUBTRACTION" -> moving.then(Moving.Step.MINUS, number);
                    case "MULTIPLICATION" -> moving.then(Moving.Step.TIMES, number);
                    case "DIVISION" -> moving.then(Moving.Step.BY, number);
                    default -> null;
                };
                if (result != null) {
                    return result;
                }
            } else if (second instanceof final Moving moving && isNumber(first)) {
                final double number = ((Number) first).doubleValue();
                final Moving result = switch (this.operator) {
                    case "ADDITION" -> moving.then(Moving.Step.PLUS, number);
                    case "SUBTRACTION" -> moving.then(Moving.Step.FROM, number);
                    case "MULTIPLICATION" -> moving.then(Moving.Step.TIMES, number);
                    default -> null;
                };
                if (result != null) {
                    return result;
                }
            }
            final Object one = sight.exact(first);
            final Object other = sight.exact(second);
            if (one == sight.subject || other == sight.subject) {
                throw Sight.STOP;
            }
            final Object result = sight.hands.calculate(this.chain, one, other);
            return result == null ? null : sight.exact(result);
        }
    }

    static boolean isNumber(final Object value) {
        return value instanceof Long || value instanceof Double;
    }

    static final class Floor extends Part {
        private final Part value;

        Floor(final Part value) {
            this.value = value;
        }

        /** What Skript's floor() does. */
        private static double floor(final double value) {
            return Math.floor(value + 1.0e-10);
        }

        @Override
        Object of(final Sight sight) {
            final Object value = this.value.of(sight);
            if (value instanceof final Moving moving) {
                final double floor = floor(sight.at(moving));
                sight.keep(moving, floor, floor + 1.0 - 1.0e-10, number -> floor(number) == floor);
                return (long) floor;
            }
            final Object exact = sight.exact(value);
            if (exact == null || exact instanceof Long) {
                return exact;
            }
            return exact instanceof final Number number ? (Object) (long) floor(number.doubleValue()) : UNKNOWN.of(sight);
        }
    }

    /** A function of Skript that gives the same for the same numbers. */
    static final class Simple extends Part {
        private final Object function;
        private final int count;
        private final Part first;
        private final Part second;
        private final boolean modulo;

        Simple(final Object function, final int count, final Part first, final Part second, final boolean modulo) {
            this.function = function;
            this.count = count;
            this.first = first;
            this.second = second;
            this.modulo = modulo;
        }

        @Override
        Object of(final Sight sight) {
            final Object one = this.first.of(sight);
            final Object other = this.count > 1 ? this.second.of(sight) : null;
            if (this.modulo && one instanceof final Moving moving && isNumber(other)) {
                final Object result = sight.modulo(moving, ((Number) other).doubleValue());
                if (result != null) {
                    return result;
                }
            }
            final Object first = sight.exact(one);
            final Object second = sight.exact(other);
            if (first != null && !(first instanceof Number) || second != null && !(second instanceof Number)) {
                throw Sight.STOP;
            }
            final Object result = sight.hands.simple(this.function, this.count, first, second);
            return result == null ? null : sight.exact(result);
        }
    }

    /** A function of a script. */
    static final class Call extends Part {
        private final Object reference;
        private final Object function;
        private final Part[] given;
        private final Lines[] lines;
        private final Class<?>[] types;

        /** @param lines of the function, one that is filled in later, as a function can call itself */
        Call(final Object reference, final Object function, final Part[] given, final Lines[] lines, final Class<?>[] types) {
            this.reference = reference;
            this.function = function;
            this.given = given;
            this.lines = lines;
            this.types = types;
        }

        @Override
        Object of(final Sight sight) {
            final Lines lines = this.lines[0];
            if (lines == null || sight.depth > 8 || !sight.hands.isFunction(this.reference, this.function)) {
                throw Sight.STOP;
            }
            final Object[] locals = new Object[lines.locals];
            for (int i = 0; i < this.given.length; ++i) {
                final Object value = this.given[i] == null ? null : this.given[i].of(sight);
                if (lines.parameters[i] >= 0) {
                    locals[lines.parameters[i]] = value;
                }
            }
            final Object[] outer = sight.locals;
            final boolean[] written = sight.written;
            sight.locals = locals;
            sight.written = null;
            ++sight.depth;
            final Object result = lines.run(sight);
            --sight.depth;
            sight.locals = outer;
            sight.written = written;
            return result == Lines.OVER ? null : typed(result, this.types, sight);
        }
    }

    // --- conditions

    static final class All extends Part {
        private final Part[] parts;
        private final boolean and;

        All(final Part[] parts, final boolean and) {
            this.parts = parts;
            this.and = and;
        }

        @Override
        Object of(final Sight sight) {
            throw Sight.STOP;
        }

        @Override
        boolean holds(final Sight sight) {
            for (final Part part : this.parts) {
                if (part.holds(sight) != this.and) {
                    return !this.and;
                }
            }
            return this.and;
        }
    }

    /** A condition on items of the player that Skript decides itself. */
    static final class Items extends Part {
        private final Object condition;
        private final long slots;

        Items(final Object condition, final long slots) {
            this.condition = condition;
            this.slots = slots;
        }

        @Override
        Object of(final Sight sight) {
            throw Sight.STOP;
        }

        @Override
        boolean holds(final Sight sight) {
            return sight.holds(this.condition, this.slots);
        }
    }

    static final class IsSet extends Part {
        private final Part value;
        private final boolean negated;

        IsSet(final Part value, final boolean negated) {
            this.value = value;
            this.negated = negated;
        }

        @Override
        Object of(final Sight sight) {
            throw Sight.STOP;
        }

        @Override
        boolean holds(final Sight sight) {
            return this.value.isSet(sight) != this.negated;
        }
    }

    /** Whether the player is on the ground and the like. */
    static final class Flag extends Part {
        private final Object condition;
        private final Part value;
        private final int flag;
        private final boolean negated;

        Flag(final Object condition, final Part value, final int flag, final boolean negated) {
            this.condition = condition;
            this.value = value;
            this.flag = flag;
            this.negated = negated;
        }

        @Override
        Object of(final Sight sight) {
            throw Sight.STOP;
        }

        @Override
        boolean holds(final Sight sight) {
            if (this.value.of(sight) != sight.subject) {
                throw Sight.STOP;
            }
            final boolean is = sight.flags(this.flag) != 0;
            if (is != sight.hands.holds(sight.subject, this.condition)) {
                throw Sight.STOP;
            }
            return is != this.negated;
        }
    }

    static final class Compare extends Part {
        private final Part first;
        private final Part second;
        private final Part third;
        private final Object relation;
        private final Object atLeast;
        private final Object atMost;
        private final boolean notEqual;
        private final Object comparator;
        private final boolean negated;
        /** For a block that is compared with a constant. */
        private final BlockTest block;

        /**
         * @param atLeast  Skript's constant for "greater or equal"
         * @param notEqual whether the relation is "not equal"
         */
        Compare(final Part first, final Part second, final Part third, final Object relation, final Object atLeast, final Object atMost, final boolean notEqual, final Object comparator, final boolean negated) {
            this.first = first;
            this.second = second;
            this.third = third;
            this.relation = relation;
            this.atLeast = atLeast;
            this.atMost = atMost;
            this.notEqual = notEqual;
            this.comparator = comparator;
            this.negated = negated;
            this.block = third == null && second instanceof final Constant constant && constant.value != null ? new BlockTest(constant.value, relation, comparator) : null;
        }

        @Override
        Object of(final Sight sight) {
            throw Sight.STOP;
        }

        @Override
        boolean holds(final Sight sight) {
            final Object one = this.first.of(sight);
            if (one == null) {
                return this.negated;
            }
            final Object other = this.second.of(sight);
            if (other == null) {
                return this.negated;
            }
            if (this.third == null) {
                return this.is(sight, one, other, this.relation) != this.negated;
            }
            final Object last = this.third.of(sight);
            if (last == null) {
                return this.negated;
            }
            if (!(one instanceof Moving || one instanceof Sight.Gap || isNumber(one)) || !isNumber(other) || !isNumber(last)) {
                // times of the day go round
                throw Sight.STOP;
            }
            final boolean between = this.is(sight, one, other, this.atLeast) && this.is(sight, one, last, this.atMost)
                || this.is(sight, one, last, this.atLeast) && this.is(sight, one, other, this.atMost);
            return (this.notEqual ^ between) != this.negated;
        }

        private boolean is(final Sight sight, final Object first, final Object second, final Object relation) {
            final Hands hands = sight.hands;
            if (first instanceof final Sight.Spot spot) {
                if (this.block == null) {
                    throw Sight.STOP;
                }
                return sight.test(spot, this.block);
            }
            if ((first instanceof final Moving moving && !moving.isFloat() || first instanceof Sight.Gap) && isNumber(second) && Double.isFinite(((Number) second).doubleValue())
                && hands.comparesNumbers(this.comparator)) {
                final double to = ((Number) second).doubleValue();
                if (first instanceof final Sight.Gap gap) {
                    final double distance = sight.distance(gap);
                    final boolean result = hands.compares(distance, second, relation, this.comparator);
                    sight.within(Math.abs(distance - to) - 1.0e-9 * (1.0 + distance + Math.abs(to)));
                    return result;
                }
                final Moving moving = (Moving) first;
                final double value = sight.at(moving);
                sight.keep(moving, from(value - to, to), to(value - to, to), same(value - to, to, true));
                return hands.compares(value, second, relation, this.comparator);
            }
            if (second instanceof final Moving moving && !moving.isFloat() && isNumber(first) && Double.isFinite(((Number) first).doubleValue()) && hands.comparesNumbers(this.comparator)) {
                final double to = ((Number) first).doubleValue();
                final double value = sight.at(moving);
                sight.keep(moving, from(value - to, to), to(value - to, to), same(to - value, to, false));
                return hands.compares(first, value, relation, this.comparator);
            }
            final Object one = sight.exact(first);
            final Object other = sight.exact(second);
            if (one == sight.subject || other == sight.subject) {
                throw Sight.STOP;
            }
            if (one instanceof final String text && other instanceof final String with && !text.equals(with) && text.equalsIgnoreCase(with)) {
                // Skript has a setting for it that can change
                throw Sight.STOP;
            }
            return hands.compares(one, other, relation, this.comparator);
        }

        private static final double NEAR = 1.0e-10;

        private static double from(final double difference, final double to) {
            return difference >= NEAR ? to + NEAR : difference > -NEAR ? to - NEAR : Double.NEGATIVE_INFINITY;
        }

        private static double to(final double difference, final double to) {
            return difference >= NEAR ? Double.POSITIVE_INFINITY : difference > -NEAR ? to + NEAR : to - NEAR;
        }

        /** Whether another number is on the same side, the way Skript compares two numbers. */
        private static DoublePredicate same(final double difference, final double to, final boolean first) {
            final int now = side(difference);
            return first ? number -> side(number - to) == now : number -> side(to - number) == now;
        }

        private static int side(final double difference) {
            return Math.abs(difference) < NEAR ? 0 : difference > 0 ? 1 : -1;
        }
    }

    // --- lines

    /** Gives a variable a value or takes it. For a global one that has it already nothing happens; anything else is an effect. */
    static final class Change extends Part {
        private final Local local;
        private final Title global;
        private final Part value;
        private final String mode;
        private final Object operator;

        Change(final Local local, final Title global, final Part value, final String mode, final Object operator) {
            this.local = local;
            this.global = global;
            this.value = value;
            this.mode = mode;
            this.operator = operator;
        }

        @Override
        Object of(final Sight sight) {
            if (this.local != null) {
                this.local(sight);
                return null;
            }
            final Name name = this.global.name(sight);
            if (name.list || !sight.hands.sameIsNothing() || !weft.skript.SkriptPatches.SAME.enabled()) {
                throw Sight.STOP;
            }
            switch (this.mode) {
                case "DELETE" -> {
                    if (sight.read(name, true) != null || !sight.hands.inTree(name, null)) {
                        throw Sight.STOP;
                    }
                }
                case "SET" -> {
                    // first what is there: it differs most of the time, and then nothing else has to stay as it is
                    final Object value = sight.exact(this.value.of(sight));
                    final Object there = value == null ? sight.read(name, true) : sight.read(name, false);
                    if (value == sight.subject && value != null || !Objects.equals(value, there) || !sight.hands.inTree(name, value)) {
                        throw Sight.STOP;
                    }
                }
                default -> throw Sight.STOP;
            }
            return null;
        }

        private void local(final Sight sight) {
            switch (this.mode) {
                case "DELETE" -> this.local.set(sight, null);
                case "SET" -> this.local.set(sight, this.value.of(sight));
                case "ADD", "REMOVE" -> {
                    final Object by = sight.exact(this.value.of(sight));
                    if (by == null) {
                        return;
                    }
                    final Object before = sight.exact(this.local.of(sight));
                    if (!isNumber(by) || before != null && !isNumber(before)) {
                        throw Sight.STOP;
                    }
                    final Object sum = sight.hands.sum(before, by, this.operator);
                    if (sum == Code.OTHER) {
                        throw Sight.STOP;
                    }
                    if (sum != Code.SAME) {
                        this.local.set(sight, sum);
                    }
                }
                default -> throw Sight.STOP;
            }
        }
    }
}
