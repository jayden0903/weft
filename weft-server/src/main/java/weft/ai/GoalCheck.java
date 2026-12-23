package weft.ai;

import ca.spottedleaf.moonrise.common.util.ThreadUnsafeRandom;
import com.mojang.logging.LogUtils;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import org.slf4j.Logger;
import weft.Verify;
import weft.entity.ForeignDraws;

/**
 * Compares {@link GoalRules} and {@link GoalDraws} with what the goals do. Only used when {@link weft.Weft#VERIFY} is on.
 *
 * <p>Each side runs from the same state: the fields of the goal with the lists in them, those of the mob (one level deep, for every
 * sixteenth goal, there are hundreds) and the random numbers.</p>
 */
public final class GoalCheck {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final ClassValue<Field[]> FIELDS = new ClassValue<>() {
        @Override
        protected Field[] computeValue(final Class<?> type) {
            final List<Field> fields = new ArrayList<>();
            for (Class<?> current = type; current != null; current = current.getSuperclass()) {
                for (final Field field : current.getDeclaredFields()) {
                    final boolean variable = !Modifier.isFinal(field.getModifiers()) || Goal.class.isAssignableFrom(type) && List.class.isAssignableFrom(field.getType());
                    if (variable && !Modifier.isStatic(field.getModifiers())) {
                        field.setAccessible(true);
                        fields.add(field);
                    }
                }
            }
            return fields.toArray(Field[]::new);
        }
    };

    private static final Set<String> UNKNOWN = ConcurrentHashMap.newKeySet();

    /** The goal whose canUse is running, and what the rule expects after the draw. Each thread that ticks mobs has its own. */
    private static final class Watch {
        int checks;
        @Nullable
        Goal watched;
        @Nullable
        Mob mob;
        long expectedState;
        Object[] expectedFields;
        boolean reached;
        boolean asExpected;
        /** The goal must not go on after its draw: it would search twice, and call events twice. */
        boolean stopsThere;

        void begin(final Goal goal, final Mob mob, final long state, final Object[] fields) {
            this.watched = goal;
            this.mob = mob;
            this.expectedState = state;
            this.expectedFields = fields;
            this.reached = false;
        }

        void end() {
            this.watched = null;
            this.mob = null;
            this.expectedFields = null;
        }
    }

    private static final ThreadLocal<Watch> WATCH = ThreadLocal.withInitial(Watch::new);

    private static final class Stop extends RuntimeException {
        private static final Stop STOP = new Stop();

        private Stop() {
            super(null, null, false, false);
        }
    }

    /** For the selectors of the mob that ticked last. */
    private static final ThreadLocal<Map<GoalSelector, Map<Goal.Flag, WrappedGoal>>> LOCKS = ThreadLocal.withInitial(java.util.IdentityHashMap::new);

    private GoalCheck() {
    }

    private static Object[] read(final Object object) {
        final Field[] fields = FIELDS.get(object.getClass());
        final Object[] values = new Object[fields.length];
        try {
            for (int i = 0; i < fields.length; ++i) {
                final Object value = fields[i].get(object);
                values[i] = isList(fields[i]) ? new ArrayList<>((List<?>) value) : value;
            }
        } catch (final IllegalAccessException impossible) {
            throw new AssertionError(impossible);
        }
        return values;
    }

    /** A list of a goal that is changed in place. */
    private static boolean isList(final Field field) {
        return Modifier.isFinal(field.getModifiers());
    }

    private static boolean isSame(final Field field, final Object a, final Object b) {
        return field.getType().isPrimitive() || isList(field) ? a.equals(b) : a == b;
    }

    private static void write(final Object object, final Object[] values) {
        final Field[] fields = FIELDS.get(object.getClass());
        try {
            for (int i = 0; i < fields.length; ++i) {
                final Object now = fields[i].get(object);
                if (isSame(fields[i], now, values[i])) {
                    continue;
                }
                if (isList(fields[i])) {
                    @SuppressWarnings("unchecked") final List<Object> list = (List<Object>) now;
                    list.clear();
                    list.addAll((List<?>) values[i]);
                } else {
                    fields[i].set(object, values[i]);
                }
            }
        } catch (final IllegalAccessException impossible) {
            throw new AssertionError(impossible);
        }
    }

    /** The names and values of the fields that differ, null if none. */
    @Nullable
    private static String difference(final Object object, final Object[] expected, final Object[] actual) {
        final Field[] fields = FIELDS.get(object.getClass());
        StringBuilder out = null;
        for (int i = 0; i < fields.length; ++i) {
            // an empty collection may be replaced by another one, and Weft's own fields are for the way that sets them
            if (!fields[i].getName().startsWith("weft$") && !isSame(fields[i], expected[i], actual[i]) && !(expected[i] instanceof final java.util.Map<?, ?> map && map.equals(actual[i]))) {
                out = (out == null ? new StringBuilder() : out.append(", ")).append(fields[i].getName()).append(' ').append(expected[i]).append(" but ").append(actual[i]);
            }
        }
        return out == null ? null : out.toString();
    }

    /** Called by goals where {@link Goal#weft$canUseAfterDraw()} begins. */
    public static void reached(final Goal goal) {
        final Watch watch = WATCH.get();
        if (goal == watch.watched && !watch.reached) {
            watch.reached = true;
            watch.asExpected = random(watch.mob).weft$value() == watch.expectedState && difference(goal, watch.expectedFields, read(goal)) == null;
            if (watch.stopsThere) {
                throw Stop.STOP;
            }
        }
    }

    private static ThreadUnsafeRandom random(final Mob mob) {
        return (ThreadUnsafeRandom) mob.getRandom();
    }

    /** {@code goal.canUse()} as Paper calls it, compared with the rule for its class. */
    public static boolean canUse(final WrappedGoal wrapped, @Nullable final Mob mob) {
        final Goal goal = wrapped.getGoal();
        final GoalRules.Rule rule = GoalRules.of(goal.getClass());
        final Watch watch = WATCH.get();
        if (rule == null && UNKNOWN.add(goal.getClass().getName())) {
            LOGGER.warn("[weft-verify] No rule for the goals of {}", goal.getClass().getName());
        }
        if (weft.turn.Turns.ENTITY_RANDOM.enabled() || mob == null || rule == null || watch.watched != null || !(mob.getRandom() instanceof ThreadUnsafeRandom) || !mob.weft$classInfo.serverClass()
            || !GoalDraws.belongsTo(goal, mob)) {
            return wrapped.canUse();
        }
        goal.weft$touched();
        final ThreadUnsafeRandom random = random(mob);
        final GoalRules.Step step = new GoalRules.Step();
        rule.describe(step, goal, mob);
        int row = 0;
        while (row < step.rows && GoalFacts.of(mob, step.needs[row]) != step.needs[row]) {
            ++row;
        }

        final Object[] mobBefore = (++watch.checks & 15) == 0 ? read(mob) : null;
        final Object[] before = read(goal);
        final long since = ForeignDraws.now();
        final long state = random.weft$value();
        final int answer = row == step.rows ? GoalDraws.REFUSES : ask(step, row, goal, mob);
        final Object[] after = read(goal);
        final long stateAfter = random.weft$value();
        final String mobChange = mobBefore == null ? null : difference(mob, mobBefore, read(mob));
        random.weft$value(state);
        write(goal, before);

        watch.begin(goal, mob, stateAfter, after);
        final boolean canUse;
        try {
            canUse = goal.canUse();
        } finally {
            watch.end();
        }
        final String difference = switch (answer) {
            case GoalDraws.REFUSES -> canUse ? "it did not refuse" : random.weft$value() != stateAfter ? "other draws" : difference(goal, after, read(goal));
            case GoalDraws.ACCEPTED -> watch.reached
                ? watch.asExpected ? null : "another state after the draw"
                : canUse && random.weft$value() == stateAfter ? difference(goal, after, read(goal)) : "the draw was not accepted";
            // canUse has been called twice now
            default -> row < step.rows && step.kind[row] == GoalRules.TWICE
                ? !canUse || random.weft$value() != stateAfter ? "another answer the second time" : difference(goal, after, read(goal))
                : stateAfter != state ? "asking made a draw" : difference(goal, before, after);
        };
        ForeignDraws.check(since, "goaldraws.rule", difference == null && mobChange == null,
            () -> goal.getClass().getName() + " of " + mob + ", kind " + answer + ": " + difference + ", " + mobChange);
        if (difference != null) {
            ForeignDraws.check(since, "goaldraws.rule." + goal.getClass().getSimpleName(), false, () -> difference); // the log of the other one is soon full
        }
        if (answer != GoalDraws.ASK) {
            Verify.check("goaldraws.certain", true, () -> "");
        }
        return canUse;
    }

    /** Null if {@code canUse} accepts its draw as well and is in the expected state then. */
    @Nullable
    private static String accepts(final Goal goal, final Mob mob, final long state, final Object[] fields) {
        final Watch watch = WATCH.get();
        watch.begin(goal, mob, state, fields);
        watch.stopsThere = true;
        try {
            return !goal.canUse() ? "did not accept its draw" : random(mob).weft$value() != state ? "made other draws" : difference(goal, fields, read(goal));
        } catch (final Stop stop) {
            return watch.asExpected ? null : "is in another state after its draw";
        } finally {
            watch.stopsThere = false;
            watch.end();
        }
    }

    private static int ask(final GoalRules.Step step, final int row, final Goal goal, final Mob mob) {
        final int parameter = step.parameter[row];
        return switch (step.kind[row]) {
            case GoalRules.CHANCE -> mob.getRandom().nextFloat() >= Float.intBitsToFloat(parameter) ? GoalDraws.REFUSES : GoalDraws.ACCEPTED;
            case GoalRules.ONE_IN -> mob.getRandom().nextInt(parameter) != 0 ? GoalDraws.REFUSES : GoalDraws.ACCEPTED;
            case GoalRules.WAITS -> {
                goal.weft$waited(1);
                yield GoalDraws.REFUSES;
            }
            case GoalRules.TIMED -> mob.level().getGameTime() < goal.weft$nextCheck() ? GoalDraws.REFUSES : goal.weft$ask();
            case GoalRules.PLAYERS -> weft.entity.PlayerReach.nobodyNearer(mob, Float.intBitsToFloat(parameter)) ? GoalDraws.REFUSES : goal.weft$ask();
            case GoalRules.OWN -> goal.weft$ask();
            case GoalRules.TWICE -> goal.canUse() ? GoalDraws.ASK : GoalDraws.REFUSES;
            default -> GoalDraws.ASK;
        };
    }

    /** What {@link GoalDraws} remembers, compared with what the goals and the selectors say. Before each tick. */
    static void state(final GoalDraws draws) {
        LOCKS.get().clear(); // a value holds its key: the map would keep every mob
        final List<WrappedGoal> goals = new ArrayList<>(draws.mob.targetSelector.weft$set());
        goals.addAll(draws.mob.goalSelector.weft$set());
        final String difference = goals.equals(Arrays.asList(draws.goals)) ? draws.difference() : "other goals";
        Verify.check("goaldraws.state", difference == null, () -> draws.mob + ": " + difference);
    }

    /** Who holds which flag as Paper has it: the stopped goals lose theirs here, and later only a goal that starts takes one. */
    static void unlocked(final GoalDraws draws, final int from, final int to) {
        for (final int goal : new int[] {from, to - 1}) {
            if (from == to) {
                return;
            }
            final Map<Goal.Flag, WrappedGoal> held = new EnumMap<>(Goal.Flag.class);
            draws.selector(goal).weft$lockedFlags().forEach((flag, holder) -> {
                if (holder.isRunning()) {
                    held.put(flag, holder);
                }
            });
            LOCKS.get().put(draws.selector(goal), held);
        }
    }

    public static void started(final GoalSelector selector, final WrappedGoal goal) {
        final Map<Goal.Flag, WrappedGoal> held = LOCKS.get().get(selector);
        if (held != null) {
            for (final Goal.Flag flag : Goal.Flag.values()) {
                if ((goal.getFlags().getBackingSet() >>> flag.ordinal() & 1L) != 0L) {
                    held.put(flag, goal);
                }
            }
        }
    }

    private static void locks(final GoalDraws draws, final int from, final int to) {
        for (final int goal : from == to ? new int[0] : new int[] {from, to - 1}) {
            final GoalSelector selector = draws.selector(goal);
            final Map<Goal.Flag, WrappedGoal> held = LOCKS.get().get(selector);
            Verify.check("goaldraws.locks", selector.weft$lockedFlags().equals(held), () -> draws.mob + ": " + selector.weft$lockedFlags() + " and " + held);
        }
    }

    /** Neither selector is due in this turn, with those that they have not been told about. */
    static void idleTurn(final Mob mob) {
        Verify.check("goaldraws.idle", mob.weft$idleTurnsOwed <= mob.goalSelector.weft$idleTurns() && mob.weft$idleTurnsOwed <= mob.targetSelector.weft$idleTurns(), mob::toString);
    }

    /**
     * {@link GoalDraws#run}, compared with {@code canUse} of all goals that it says refuse, and with the draw of the one that it
     * says accepts.
     *
     * @param from the first goal, and the one after the last in {@code to}
     * @param row  the first row, and the one after the last in {@code end}
     */
    static int run(final GoalDraws draws, final int from, final int to, final int row, final int end) {
        final Mob mob = draws.mob;
        final WrappedGoal[] goals = draws.goals;
        final long asked = draws.asked;
        locks(draws, from, to);
        for (int i = from; i < to; ++i) {
            final WrappedGoal goal = goals[i];
            final boolean isAsked = (asked >>> i & 1L) != 0L;
            Verify.check("goaldraws.asked", isAsked == draws.selector(i).weft$asks(goal), () -> goal.getGoal() + " of " + mob + ": " + isAsked);
        }
        if (!(mob.getRandom() instanceof final ThreadUnsafeRandom random)) {
            return draws.run(row, end);
        }
        final int[] owedBefore = draws.owed();
        final Object[][] before = new Object[goals.length][];
        for (int i = from; i < to; ++i) {
            before[i] = read(goals[i].getGoal());
        }
        final long since = ForeignDraws.now();
        final long state = random.weft$value();
        final int index = draws.run(row, end);
        final long stateAfter = random.weft$value();
        final int[] owedAfter = draws.owed();
        final Object[][] after = new Object[goals.length][];
        for (int i = from; i < to; ++i) {
            after[i] = read(goals[i].getGoal());
        }

        // Paper's way from the same state, with counters that know everything
        random.weft$value(state);
        String difference = null;
        for (int i = from; i < to; ++i) {
            final Goal goal = goals[i].getGoal();
            write(goal, before[i]);
            if (owedBefore[i] != 0) {
                goal.weft$waited(owedBefore[i]);
            }
            if ((index < 0 || i < index) && (asked >>> i & 1L) != 0L && goal.canUse()) {
                difference = goal + " did not refuse";
            }
        }
        if (difference == null && index >= 0 && draws.isAccepted()) {
            final String accepted = accepts(goals[index].getGoal(), mob, stateAfter, after[index]);
            difference = accepted == null ? null : goals[index].getGoal() + " " + accepted;
        } else if (difference == null && random.weft$value() != stateAfter) {
            difference = "other draws";
        }
        for (int i = from; i < to; ++i) {
            final Goal goal = goals[i].getGoal();
            final Object[] paper = read(goal);
            write(goal, after[i]);
            if (owedAfter[i] != 0) {
                goal.weft$waited(owedAfter[i]);
            }
            if (difference == null && i != index) {
                difference = difference(goal, paper, read(goal));
            }
            write(goal, after[i]);
        }
        random.weft$value(stateAfter);
        final String result = difference;
        ForeignDraws.check(since, "goaldraws.run", result == null, () -> mob + " with " + Arrays.stream(goals).map(WrappedGoal::getGoal).toList() + " from " + from + " stopped at " + index + ": " + result);
        return index;
    }
}
