package weft.ai;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.goal.PanicGoal;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import weft.Switch;
import weft.Weft;
import weft.entity.GoalSet;
import weft.entity.PlayerReach;

/**
 * Both goal selectors of a mob as one short list of numbers. A mob asks about fifteen goals every other tick whether they want to
 * start, and nearly every time they refuse, because of a fact about the mob or because of a random draw, see {@link GoalRules}.
 * Each goal is four objects, and at the start of a tick none of them is in a cache. Here only this object and
 * {@link #program} are read, the draws are the same in the same order, and Paper's code goes on at the goal that accepts.
 *
 * <p>The goals that run are bits of {@link #running}: nobody looks at the others to find them.</p>
 *
 * <p>Kept right by its key and by reports: {@link GoalSet} tells about other goals, {@link WrappedGoal} about starts and stops,
 * a goal about its own changes with {@link Goal#weft$changed()}, and whoever else uses a goal calls {@link Goal#weft$touched()}
 * before. The facts are looked at every time. A field of the mob, it holds nothing but the mob's own objects.</p>
 */
public final class GoalDraws {

    public static final Switch SWITCH = Switch.of("goaldraws", true);

    /** {@code canUse} returns false, and everything it would have changed has been changed. */
    public static final int REFUSES = 0;
    /** The random draw has been made and did not refuse: {@link Goal#weft$canUseAfterDraw()} goes on. */
    public static final int ACCEPTED = 1;
    /** Nothing has been done: {@code canUse} has to be called. */
    public static final int ASK = 2;

    /** Every goal refused. */
    private static final int NOBODY = -1;

    private static final int KIND = 7;
    private static final long NO_ROW = -1L;

    /** All fields of a goal class that name the mob it belongs to. */
    private static final ClassValue<Field[]> OWNERS = new ClassValue<>() {
        @Override
        protected Field[] computeValue(final Class<?> type) {
            final List<Field> owners = new ArrayList<>();
            for (Class<?> current = type; current != Goal.class && current != null; current = current.getSuperclass()) {
                for (final Field field : current.getDeclaredFields()) {
                    // DoorInteractGoal's is not final
                    final boolean owner = Modifier.isFinal(field.getModifiers()) || field.getName().equals("mob");
                    if (owner && !Modifier.isStatic(field.getModifiers()) && Entity.class.isAssignableFrom(field.getType())) {
                        field.setAccessible(true);
                        owners.add(field);
                    }
                }
            }
            return owners.toArray(Field[]::new);
        }
    };

    final Mob mob;
    private final GoalSelector targetSelector;
    private final GoalSelector goalSelector;
    private final GoalSet targetSet;
    private final GoalSet goalSet;
    /** The goals are still these. */
    private boolean valid = true;
    private final boolean usable;

    // Every tick. A goal is a bit: first those of the target selector, then those of the goal selector, each in the order of its set
    long running;
    /** Those that want a tick in every tick when they run. */
    private long everyTick;
    /** Those whose rows have to be made again. */
    private long stale;
    /** Those that count down in the {@link #program} and do not know yet how far. */
    private long waiting;
    /** What decides about the rows in the program for each selector, bits of {@link GoalFacts}. */
    private long targetsUse;
    private long goalsUse;
    private long facts;
    private long[] program;
    private int targets;
    /** Where the rows of the goal selector begin in the program. */
    private int split;
    private int length;
    private int attributes;
    private boolean askedKnown;
    /** A goal has stopped, so its flags have to be freed when the selector ticks the next time. */
    private boolean targetsLocked;
    private boolean goalsLocked;
    private boolean linked;
    private boolean accepted;

    // only if something changed
    /** Those that {@link GoalSelector#tick()} asks: they do not run, and the flags they need are free or held by a less important goal. */
    long asked;
    /** Those whose rows depend on more than the class and the final fields. */
    private long changing;
    /** Those whose rows depend on attributes. */
    private long measured;
    WrappedGoal[] goals;
    Goal[] raw;
    private byte[] flags;
    private int[] priorities;
    private int targetsDisabled;
    private int goalsDisabled;
    /** Up to {@link GoalRules.Step#MAX_ROWS} rows for every goal: the facts it needs, and the kind, the index of the goal from bit 3 on, the parameter from bit 32 on. */
    private long[] needs;
    private long[] ops;

    private GoalDraws(final Mob mob, final GoalSet targetSet, final GoalSet goalSet) {
        this.mob = mob;
        this.targetSelector = mob.targetSelector;
        this.goalSelector = mob.goalSelector;
        this.targetSet = targetSet;
        this.goalSet = goalSet;
        this.usable = this.describeGoals(targetSet.array(), goalSet.array());
        targetSet.reportTo(this);
        goalSet.reportTo(this);
    }

    /** What is known about the goals of the mob. Null if Paper's way has to be used, because of a goal without a rule or something of a plugin. */
    @Nullable
    public static GoalDraws of(final Mob mob) {
        final GoalDraws draws = mob.weft$goalDraws;
        return draws != null && draws.isCurrent() && GoalSet.SWITCH.on() ? draws.usable ? draws : null : replace(mob);
    }

    /** Plugins replace the selectors, and with reflection their sets. */
    private boolean isCurrent() {
        return this.valid && this.goalSelector == this.mob.goalSelector && this.targetSelector == this.mob.targetSelector
            && this.goalSelector.weft$set() == this.goalSet && this.targetSelector.weft$set() == this.targetSet;
    }

    @Nullable
    private static GoalDraws replace(final Mob mob) {
        if (mob.weft$goalDraws != null) {
            mob.weft$goalDraws.settle();
            mob.weft$goalDraws = null;
        }
        if (!mob.weft$classInfo.serverClass() || !GoalSet.SWITCH.on() || !isUsual(mob.goalSelector) || !isUsual(mob.targetSelector)) {
            return null;
        }
        final GoalDraws draws = new GoalDraws(mob, (GoalSet) mob.targetSelector.weft$set(), (GoalSet) mob.goalSelector.weft$set());
        mob.weft$goalDraws = draws;
        return draws.usable ? draws : null;
    }

    private static boolean isUsual(@Nullable final GoalSelector selector) {
        return selector != null && selector.getClass() == GoalSelector.class && selector.weft$set() instanceof GoalSet;
    }

    private boolean describeGoals(final WrappedGoal[] targets, final WrappedGoal[] others) {
        final int size = targets.length + others.length;
        if (size > Long.SIZE || this.targetSelector.weft$mob != this.mob || this.goalSelector.weft$mob != this.mob) {
            return false; // a selector that another mob uses as well
        }
        this.targets = targets.length;
        this.goals = Arrays.copyOf(targets, size);
        System.arraycopy(others, 0, this.goals, targets.length, others.length);
        this.raw = new Goal[size];
        this.flags = new byte[size];
        this.priorities = new int[size];
        for (int i = 0; i < size; ++i) {
            final WrappedGoal wrapped = this.goals[i];
            final Goal goal = this.raw[i] = wrapped.getGoal();
            // the last one: such a goal cannot replace the placeholder for a free flag
            if (wrapped.getClass() != WrappedGoal.class || GoalRules.of(goal.getClass()) == null || wrapped.getPriority() == Integer.MAX_VALUE
                || !belongsTo(goal, this.mob)) {
                return false;
            }
            for (int j = 0; j < i; ++j) {
                if (this.raw[j] == goal) {
                    return false; // only one can be told about changes
                }
            }
            this.flags[i] = (byte) goal.getFlags().getBackingSet();
            this.priorities[i] = wrapped.getPriority();
            this.everyTick |= goal.requiresUpdateEveryTick() ? 1L << i : 0L;
            this.running |= wrapped.isRunning() ? 1L << i : 0L;
        }
        this.targetsDisabled = this.targetSelector.weft$disabledFlags();
        this.goalsDisabled = this.goalSelector.weft$disabledFlags();
        this.needs = new long[size * GoalRules.Step.MAX_ROWS];
        this.ops = new long[size * GoalRules.Step.MAX_ROWS];
        this.program = new long[size];
        this.targetsLocked = this.goalsLocked = true;
        this.stale = part(0, size);
        for (int i = 0; i < size; ++i) {
            this.goals[i].weft$draws = this.raw[i].weft$draws = this;
            this.goals[i].weft$index = this.raw[i].weft$index = i;
        }
        return true;
    }

    static Field[] owners(final Class<?> goal) {
        return OWNERS.get(goal);
    }

    /** Plugins can give a mob the goal of another one. */
    static boolean belongsTo(final Goal goal, final Mob mob) {
        final Field[] owners = owners(goal.getClass());
        try {
            for (final Field owner : owners) {
                if (owner.get(goal) != mob) {
                    return false;
                }
            }
        } catch (final IllegalAccessException impossible) {
            throw new AssertionError(impossible);
        }
        return owners.length != 0;
    }

    // ---- reports

    /** Other goals, or a goal has other flags. */
    public void goalsChanged() {
        this.valid = false;
    }

    /** @param flags those that are disabled now */
    public void disabledFlagsChanged(final GoalSelector selector, final int flags) {
        if (selector == this.goalSelector) {
            this.goalsDisabled = flags;
        } else if (selector == this.targetSelector) {
            this.targetsDisabled = flags;
        }
        this.askedKnown = false;
    }

    public void started(final int goal) {
        this.running |= 1L << goal;
        this.askedKnown = false;
        this.touched(goal);
    }

    public void stopped(final int goal) {
        this.running &= ~(1L << goal);
        this.askedKnown = false;
        if (goal < this.targets) {
            this.targetsLocked = true;
        } else {
            this.goalsLocked = true;
        }
        this.touched(goal);
    }

    /** See {@link Goal#weft$changed()}. */
    public void changed(final int goal) {
        this.stale |= 1L << goal;
    }

    /** Before somebody else uses a goal. */
    public void touched(final int goal) {
        final long bit = 1L << goal;
        if ((this.waiting & bit) != 0L) {
            this.settle(goal);
        }
        this.stale |= this.changing & bit;
    }

    /** Before somebody may use any goal. */
    public void touched() {
        this.settle();
        this.stale |= this.changing;
    }

    /** Tells the goals that count down how far they are. */
    private void settle() {
        for (long rest = this.waiting; rest != 0L; rest &= rest - 1L) {
            this.settle(Long.numberOfTrailingZeros(rest));
        }
    }

    private void settle(final int goal) {
        this.waiting &= ~(1L << goal);
        for (int row = 0; row < this.length; ++row) {
            if (goal(this.program[row]) == goal) {
                final Goal waits = this.raw[goal];
                waits.weft$waited(waits.weft$waits() - parameter(this.program[row]));
                return;
            }
        }
    }

    // ---- the rows

    private static int goal(final long op) {
        return (int) op >>> 3 & 63;
    }

    private static int parameter(final long op) {
        return (int) (op >>> 32);
    }

    private static long withParameter(final long op, final int parameter) {
        return op & 0xFFFFFFFFL | (long) parameter << 32;
    }

    /** The bits of the goals from one index up to another. */
    private static long part(final int from, final int to) {
        return from == to ? 0L : -1L >>> Long.SIZE - (to - from) << from;
    }

    private void describe() {
        final GoalRules.Step step = new GoalRules.Step(); // not shared: mobs may be ticked on several threads
        for (long rest = this.stale; rest != 0L; rest &= rest - 1L) {
            final int goal = Long.numberOfTrailingZeros(rest);
            final long bit = 1L << goal;
            if ((this.waiting & bit) != 0L) {
                this.settle(goal);
            }
            step.clear();
            GoalRules.of(this.raw[goal].getClass()).describe(step, this.raw[goal], this.mob);
            for (int i = 0, row = goal * GoalRules.Step.MAX_ROWS; i < GoalRules.Step.MAX_ROWS; ++i, ++row) {
                this.needs[row] = step.needs[i];
                this.ops[row] = i < step.rows ? step.kind[i] | (long) goal << 3 | (long) step.parameter[i] << 32 : NO_ROW;
            }
            this.changing = step.changing ? this.changing | bit : this.changing & ~bit;
            this.measured = step.kind[0] == GoalRules.PLAYERS ? this.measured | bit : this.measured & ~bit;
        }
        this.attributes = this.mob.weft$attributeChanges;
        this.stale = 0L;
        this.askedKnown = false; // the goals may need other facts
    }

    private void findAsked() {
        this.askedKnown = true;
        this.linked = false;
        final int size = this.goals.length;
        this.asked = this.targetSelector.weft$askedGoals(this, 0, this.targets) | this.goalSelector.weft$askedGoals(this, this.targets, size);
        this.targetsUse = this.factsFor(this.asked & part(0, this.targets));
        this.goalsUse = this.factsFor(this.asked & part(this.targets, size));
    }

    private long factsFor(final long goals) {
        long used = 0L;
        for (long rest = goals; rest != 0L; rest &= rest - 1L) {
            final int row = Long.numberOfTrailingZeros(rest) * GoalRules.Step.MAX_ROWS;
            for (int i = row; i < row + GoalRules.Step.MAX_ROWS && this.ops[i] != NO_ROW; ++i) {
                used |= this.needs[i];
            }
        }
        return used;
    }

    /** The next question which goals are asked needs a new look: something decides about it that nobody reports. */
    public void askEveryTime(final GoalSelector selector) {
        this.askedKnown = false;
        if (selector == this.goalSelector) {
            this.goalsLocked = true;
        } else {
            this.targetsLocked = true;
        }
    }

    /** Between the first two loops of {@link GoalSelector#tick()}: what stopped goals hold is free now, and stays so until the next tick. */
    private void unlockFlags(final int from, final int to) {
        if (this.targetsLocked && from < this.targets) {
            this.targetsLocked = false;
            this.askedKnown = false;
            this.targetSelector.weft$unlockFlags();
        }
        if (this.goalsLocked && to > this.targets) {
            this.goalsLocked = false;
            this.askedKnown = false;
            this.goalSelector.weft$unlockFlags();
        }
        if (Weft.VERIFY) {
            GoalCheck.unlocked(this, from, to);
        }
    }

    public boolean mayStart(final int goal, final long disabled) {
        return ((this.running >>> goal & 1L) | this.flags[goal] & disabled) == 0L;
    }

    private int disabled(final int from) {
        return from == 0 && this.targets != 0 ? this.targetsDisabled : this.goalsDisabled;
    }

    public int flags(final int goal) {
        return this.flags[goal];
    }

    public int priority(final int goal) {
        return this.priorities[goal];
    }

    private void link(final long facts) {
        this.settle();
        this.linked = true;
        this.facts = facts;
        final int gameTime = this.gameTime();
        int length = 0;
        this.split = -1;
        for (long rest = this.asked; rest != 0L; rest &= rest - 1L) {
            final int goal = Long.numberOfTrailingZeros(rest);
            if (this.split < 0 && goal >= this.targets) {
                this.split = length;
            }
            for (int i = 0, row = goal * GoalRules.Step.MAX_ROWS; i < GoalRules.Step.MAX_ROWS && this.ops[row] != NO_ROW; ++i, ++row) {
                if ((this.needs[row] & ~facts) != 0L) {
                    continue;
                }
                long op = this.ops[row];
                switch ((int) op & KIND) {
                    case GoalRules.WAITS -> {
                        op = withParameter(op, this.raw[goal].weft$waits());
                        this.waiting |= 1L << goal;
                    }
                    case GoalRules.TIMED -> op = withParameter(op, gameTime + (int) Math.max(this.raw[goal].weft$nextCheck() - this.mob.level().getGameTime(), 0L));
                    default -> {
                    }
                }
                this.program[length++] = op;
                break;
            }
        }
        if (this.split < 0) {
            this.split = length;
        }
        this.length = length;
    }

    /** Good enough to compare times that are not years apart. */
    private int gameTime() {
        return (int) this.mob.level().getGameTime();
    }

    /**
     * Asks the goals from one index up to another in the order of {@link GoalSelector#tick()}.
     *
     * @return {@link #NOBODY}, or the first goal that does not refuse
     */
    private int ask(final int from, final int to) {
        if (this.measured != 0L && (this.attributes != this.mob.weft$attributeChanges || !this.mob.weft$isCountingAttributeChanges())) {
            this.stale |= this.measured;
        }
        if (this.stale != 0L) {
            this.describe();
        }
        if (!this.askedKnown) {
            this.findAsked();
        }
        final long used = (from < this.targets ? this.targetsUse : 0L) | (to > this.targets ? this.goalsUse : 0L);
        final long facts = this.facts & ~used | GoalFacts.of(this.mob, used);
        if (!this.linked || facts != this.facts) {
            this.link(facts);
        }
        int row = from < this.targets ? 0 : this.split;
        while (row < this.length && goal(this.program[row]) < from) {
            ++row;
        }
        final int end = to == this.targets ? this.split : this.length;
        return Weft.VERIFY ? GoalCheck.run(this, from, to, row, end) : this.run(row, end);
    }

    int run(final int from, final int end) {
        final long[] program = this.program;
        final RandomSource random = this.mob.getRandom();
        for (int row = from; row < end; ++row) {
            final long op = program[row];
            final int parameter = parameter(op);
            final int answer;
            switch ((int) op & KIND) {
                case GoalRules.CHANCE -> answer = random.nextFloat() >= Float.intBitsToFloat(parameter) ? REFUSES : ACCEPTED;
                case GoalRules.ONE_IN -> answer = random.nextInt(parameter) != 0 ? REFUSES : ACCEPTED;
                case GoalRules.WAITS -> {
                    program[row] = withParameter(op, parameter - 1);
                    if (parameter == 1) {
                        this.stale |= 1L << goal(op);
                    }
                    answer = REFUSES;
                }
                case GoalRules.TIMED -> {
                    if (this.gameTime() - parameter < 0) {
                        answer = REFUSES;
                    } else {
                        final Goal goal = this.raw[goal(op)];
                        answer = goal.weft$ask();
                        program[row] = withParameter(op, this.gameTime() + (int) Math.max(goal.weft$nextCheck() - this.mob.level().getGameTime(), 0L));
                    }
                }
                case GoalRules.PLAYERS -> {
                    final float range = Float.intBitsToFloat(parameter);
                    if (range != Float.POSITIVE_INFINITY && PlayerReach.nobodyNearer(this.mob, range)) {
                        answer = REFUSES;
                    } else {
                        final Goal goal = this.raw[goal(op)];
                        answer = goal.weft$ask();
                        if (range == Float.POSITIVE_INFINITY && answer == REFUSES) {
                            this.stale |= 1L << goal(op); // it may have a range now
                        }
                    }
                }
                case GoalRules.OWN -> answer = this.raw[goal(op)].weft$ask();
                case GoalRules.TWICE -> answer = this.raw[goal(op)].canUse() ? ASK : REFUSES;
                default -> answer = ASK;
            }
            if (answer != REFUSES) {
                this.accepted = answer == ACCEPTED;
                return goal(op);
            }
        }
        return NOBODY;
    }

    /** Whether the goal that {@link #run} returned has made its random draw. */
    boolean isAccepted() {
        return this.accepted;
    }

    /** What the counters of the goals lack, for each goal. */
    int[] owed() {
        final int[] owed = new int[this.goals.length];
        for (int row = 0; row < this.length; ++row) {
            final int goal = goal(this.program[row]);
            if ((this.waiting >>> goal & 1L) != 0L) {
                owed[goal] = this.raw[goal].weft$waits() - parameter(this.program[row]);
            }
        }
        return owed;
    }

    GoalSelector selector(final int goal) {
        return goal < this.targets ? this.targetSelector : this.goalSelector;
    }

    /** What is remembered wrongly, null if nothing. Only for {@link GoalCheck}. */
    @Nullable
    String difference() {
        for (int i = 0; i < this.goals.length; ++i) {
            final WrappedGoal goal = this.goals[i];
            final boolean same = goal.isRunning() == ((this.running >>> i & 1L) != 0L) && goal.requiresUpdateEveryTick() == ((this.everyTick >>> i & 1L) != 0L)
                && goal.getPriority() == this.priorities[i] && goal.getFlags().getBackingSet() == this.flags[i] && goal.getGoal() == this.raw[i]
                && goal.weft$draws == this && goal.weft$index == i && this.raw[i].weft$draws == this && this.raw[i].weft$index == i;
            if (!same) {
                return "something about " + this.raw[i];
            }
        }
        return this.targetsDisabled == this.targetSelector.weft$disabledFlags() && this.goalsDisabled == this.goalSelector.weft$disabledFlags() ? null : "the disabled flags";
    }

    // ---- the ticks

    /** {@code targetSelector.tick(); goalSelector.tick();} */
    public void tick() {
        if (Weft.VERIFY) {
            GoalCheck.state(this);
        }
        final int size = this.goals.length;
        if (this.running == 0L) {
            // nothing to stop and nothing to tick
            this.unlockFlags(0, size);
            final int goal = this.ask(0, size);
            if (goal == NOBODY) {
                return;
            }
            if (goal >= this.targets) {
                this.tick(this.goalSelector, this.goalSet, this.targets, size, goal);
                return;
            }
            this.tick(this.targetSelector, this.targetSet, 0, this.targets, goal);
        } else {
            this.tick(this.targetSelector, this.targetSet, 0, this.targets, NOBODY);
        }
        if (this.isCurrent()) {
            this.tick(this.goalSelector, this.goalSet, this.targets, size, NOBODY);
        } else {
            this.mob.goalSelector.tick();
        }
    }

    /** {@code targetSelector.tickRunningGoals(false); goalSelector.tickRunningGoals(false);} */
    public void tickRunningGoals() {
        if (Weft.VERIFY) {
            GoalCheck.state(this);
        }
        if ((this.running & this.everyTick) == 0L) {
            return;
        }
        this.tickRunningGoals(this.targetSelector, this.targetSet, 0, this.targets, false);
        if (this.isCurrent()) {
            this.tickRunningGoals(this.goalSelector, this.goalSet, this.targets, this.goals.length, false);
        } else {
            this.mob.goalSelector.tickRunningGoals(false);
        }
    }

    /**
     * What {@link Mob#inactiveTick()} does with the selectors.
     *
     * @return false if Paper's way has to be used
     */
    public static boolean inactiveTick(final Mob mob) {
        // both are due in every third turn
        if (mob.weft$idleTurns > 0 && mob.weft$idleGoals == mob.goalSelector && mob.weft$idleTargets == mob.targetSelector) {
            --mob.weft$idleTurns;
            ++mob.weft$idleTurnsOwed;
            if (Weft.VERIFY) {
                GoalCheck.idleTurn(mob);
            }
            return true;
        }
        mob.weft$settleIdleTurns();
        final GoalDraws draws = of(mob);
        if (draws == null) {
            return false;
        }
        draws.inactiveTick();
        return true;
    }

    private void inactiveTick() {
        if (Weft.VERIFY) {
            GoalCheck.state(this);
        }
        if (this.goalSelector.inactiveTick()) {
            this.tick(this.goalSelector, this.goalSet, this.targets, this.goals.length, NOBODY);
        }
        final GoalSelector targets = this.mob.targetSelector;
        if (targets.inactiveTick()) {
            if (this.isCurrent()) {
                this.tick(this.targetSelector, this.targetSet, 0, this.targets, NOBODY);
            } else {
                targets.tick();
            }
        }
        final int idle = this.goalSelector.weft$idleTurns();
        if (idle == this.targetSelector.weft$idleTurns()) {
            this.mob.weft$idleTurns = (byte) idle;
            this.mob.weft$idleGoals = this.goalSelector;
            this.mob.weft$idleTargets = this.targetSelector;
        }
    }

    /**
     * {@link GoalSelector#tick()} of one selector. If a goal changes the set, the selector goes on by itself.
     *
     * @param goal the goal that did not refuse, or {@link #NOBODY} if none has been asked
     */
    private void tick(final GoalSelector selector, final GoalSet set, final int from, final int to, int goal) {
        final long part = part(from, to);
        if (goal == NOBODY) {
            for (long rest = this.running & part; rest != 0L; ) {
                final int i = Long.numberOfTrailingZeros(rest);
                if ((this.flags[i] & this.disabled(from)) != 0 || !this.raw[i].canContinueToUse()) {
                    this.goals[i].stop();
                }
                if (!this.valid) {
                    selector.weft$tickAfterStopping(set, Arrays.copyOfRange(this.goals, from, to), i - from);
                    return;
                }
                rest = this.running & part & -2L << i;
            }
            this.unlockFlags(from, to);
            goal = this.ask(from, to);
        }
        while (goal != NOBODY) {
            if (this.accepted ? this.raw[goal].weft$canUseAfterDraw() : Weft.VERIFY ? GoalCheck.canUse(this.goals[goal], this.mob) : this.raw[goal].canUse()) {
                selector.weft$start(this.goals[goal]);
            }
            if (!this.valid) {
                selector.weft$tickAfterStarting(set, Arrays.copyOfRange(this.goals, from, to), goal - from);
                return;
            }
            this.touched(goal);
            goal = goal + 1 == to ? NOBODY : this.ask(goal + 1, to);
        }
        this.tickRunningGoals(selector, set, from, to, true);
    }

    /** {@link GoalSelector#tickRunningGoals} of one selector. */
    private void tickRunningGoals(final GoalSelector selector, final GoalSet set, final int from, final int to, final boolean all) {
        final long part = part(from, to) & (all ? -1L : this.everyTick);
        for (long rest = this.running & part; rest != 0L; ) {
            final int i = Long.numberOfTrailingZeros(rest);
            this.raw[i].tick();
            if (!this.valid) {
                selector.weft$tickRunningGoalsAfter(set, Arrays.copyOfRange(this.goals, from, to), i - from, all);
                return;
            }
            rest = this.running & part & -2L << i;
        }
    }

    /** Whether a goal of this selector is running. */
    public boolean isAnyRunning(final GoalSelector selector) {
        return (this.running & (selector == this.targetSelector ? part(0, this.targets) : part(this.targets, this.goals.length))) != 0L;
    }

    /** Whether a {@link PanicGoal} of the goal selector is running. */
    public boolean isPanicking() {
        for (long rest = this.running & part(this.targets, this.goals.length); rest != 0L; rest &= rest - 1L) {
            if (this.raw[Long.numberOfTrailingZeros(rest)] instanceof PanicGoal) {
                return true;
            }
        }
        return false;
    }

    /** Before the turn of the mob, see {@link weft.entity.EntityAhead}. */
    public int read() {
        return this.length + (int) this.running;
    }

    public int readProgram() {
        return this.program == null || this.program.length == 0 ? 0 : (int) this.program[0];
    }
}
