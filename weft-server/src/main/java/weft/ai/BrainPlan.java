package weft.ai;

import ca.spottedleaf.moonrise.common.util.ThreadUnsafeRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.schedule.Activity;
import weft.Verify;
import weft.Weft;
import weft.area.Here;
import weft.entity.ClassInfo;
import weft.entity.ForeignDraws;

/**
 * The behaviours of a brain that can start now, one bit each. A villager has about 80 behaviours, and most of them cannot
 * start because of its activity or its memories. The bits are right for the activities, the memory bits and the time they were
 * made for, so a tick touches only the behaviours that Paper would let do something.
 */
public final class BrainPlan<E extends LivingEntity> {

    /** A plugin can change the inner sets by reflection. After this many ticks they are compared. */
    private static final int MAX_AGE = 20;
    private static final int MAX_BEHAVIORS = 128;
    private static final int MAX_GROUPS = 64;
    private static final Map<Layout, Layout> LAYOUTS = new ConcurrentHashMap<>();

    /** What brains with the same behaviours share. A group is the behaviours of one priority and one activity. */
    private static final class Layout {

        final Activity[] activities;
        final int[] ends;
        /** Per behaviour: memories that must be present (two words) and that must be absent (two words). */
        final long[] masks;
        private final int hash;

        Layout(final Activity[] activities, final int[] ends, final long[] masks) {
            this.activities = activities;
            this.ends = ends;
            this.masks = masks;
            this.hash = (Arrays.hashCode(activities) * 31 + Arrays.hashCode(ends)) * 31 + Arrays.hashCode(masks);
        }

        @Override
        public int hashCode() {
            return this.hash;
        }

        @Override
        public boolean equals(final Object other) {
            return other instanceof Layout layout && this.hash == layout.hash && Arrays.equals(this.activities, layout.activities)
                && Arrays.equals(this.ends, layout.ends) && Arrays.equals(this.masks, layout.masks);
        }
    }

    private final Map<Integer, Map<Activity, Set<BehaviorControl<? super E>>>> source;
    private final int priorities;
    private final Layout layout;
    private final BehaviorControl<? super E>[] all;
    private int age;

    /** Behaviours that were started by anything else, on any thread: after a change no plan knows what runs. */
    private static final AtomicInteger STARTED_ELSEWHERE = new AtomicInteger();
    private int startsSeen = STARTED_ELSEWHERE.get();

    private boolean groupsAreMixed; // the activity changed in the middle of a tick
    private int activities; // the count of activity changes that the groups are right for
    private long groups; // active ones
    private long present0;
    private long present1;
    private final long known0;
    private final long known1;
    private long open0; // behaviours of active groups whose memories fit
    private long open1;

    /** Every behaviour that runs, and maybe some that do not. */
    private long running0;
    private long running1;
    /** Behaviours of plugins: their status can change at any time. */
    private long foreign0;
    private long foreign1;

    /** Behaviours that do nothing before a time they told, see {@link BehaviorControl#weft$quietUntil}. */
    private long asleep0;
    private long asleep1;
    private long wake = Long.MAX_VALUE;
    @Nullable
    private long[] wakes;

    // the last call of Brain.setActiveActivityToFirstValid that changed nothing
    @Nullable
    private List<Activity> settled;
    private int settledActivities;
    private long settled0;
    private long settled1;

    /** Null if this brain has to be asked as before. */
    @Nullable
    @SuppressWarnings("unchecked")
    public static <E extends LivingEntity> BrainPlan<E> of(final Brain<E> brain, final Map<Integer, Map<Activity, Set<BehaviorControl<? super E>>>> source) {
        final List<Activity> activities = new ArrayList<>();
        final List<BehaviorControl<? super E>> all = new ArrayList<>();
        final int[] ends = new int[MAX_GROUPS];
        for (final Map<Activity, Set<BehaviorControl<? super E>>> priority : source.values()) {
            for (final Map.Entry<Activity, Set<BehaviorControl<? super E>>> group : priority.entrySet()) {
                all.addAll(group.getValue());
                if (activities.size() == MAX_GROUPS || all.size() > MAX_BEHAVIORS) {
                    return null;
                }
                ends[activities.size()] = all.size();
                activities.add(group.getKey());
            }
        }
        return new BrainPlan<>(brain, source, activities.toArray(new Activity[0]), Arrays.copyOf(ends, activities.size()), all.toArray(new BehaviorControl[0]));
    }

    private BrainPlan(final Brain<E> brain, final Map<Integer, Map<Activity, Set<BehaviorControl<? super E>>>> source, final Activity[] activities,
                      final int[] ends, final BehaviorControl<? super E>[] all) {
        this.source = source;
        this.priorities = source.size();
        this.all = all;
        this.known0 = brain.weft$bits.known0;
        this.known1 = brain.weft$bits.known1;
        final long[] masks = new long[all.length * 4];
        for (int i = 0; i < all.length; ++i) {
            final BehaviorControl<? super E> behavior = all[i];
            final long bit = 1L << i;
            if (!ClassInfo.of(behavior.getClass()).serverClass()) {
                if (i < 64) this.foreign0 |= bit; else this.foreign1 |= bit;
            } else {
                final MemoryMask mask = behavior.weft$mask();
                if (mask != null) {
                    mask.write(masks, i * 4, this.known0, this.known1);
                }
            }
            if (behavior.getStatus() == Behavior.Status.RUNNING) {
                if (i < 64) this.running0 |= bit; else this.running1 |= bit;
            }
        }
        final Layout layout = new Layout(activities, ends, masks);
        final Layout known = LAYOUTS.putIfAbsent(layout, layout);
        this.layout = known == null ? layout : known;
        this.activities = brain.weft$activityChanges - 1;
    }

    /** Whether to make a new one, asked once per tick. */
    public boolean outdated(final Brain<E> brain, final Map<Integer, Map<Activity, Set<BehaviorControl<? super E>>>> current) {
        return current != this.source || current.size() != this.priorities || brain.weft$bits.known0 != this.known0 || brain.weft$bits.known1 != this.known1
            || ++this.age >= MAX_AGE && !this.isCurrent();
    }

    private boolean isCurrent() {
        this.age = 0;
        this.settled = null; // the requirements of an activity can have changed the same way
        int group = 0;
        int behavior = 0;
        for (final Map<Activity, Set<BehaviorControl<? super E>>> priority : this.source.values()) {
            for (final Map.Entry<Activity, Set<BehaviorControl<? super E>>> entry : priority.entrySet()) {
                if (group == this.layout.ends.length || this.layout.activities[group] != entry.getKey()
                    || this.layout.ends[group++] != behavior + entry.getValue().size()) {
                    return false;
                }
                for (final BehaviorControl<? super E> real : entry.getValue()) {
                    if (this.all[behavior++] != real) {
                        return false;
                    }
                }
            }
        }
        return group == this.layout.ends.length;
    }

    private long activeGroups(final Set<Activity> active) {
        long groups = 0L;
        for (int group = 0; group < this.layout.activities.length; ++group) {
            if (active.contains(this.layout.activities[group])) {
                groups |= 1L << group;
            }
        }
        return groups;
    }

    /** Finds the behaviours of the active groups whose memories fit now. */
    private void open(final MemoryBits bits) {
        final long p0 = this.present0 = bits.present0;
        final long p1 = this.present1 = bits.present1;
        final long[] masks = this.layout.masks;
        final int[] ends = this.layout.ends;
        long open0 = 0L;
        long open1 = 0L;
        for (long groups = this.groups; groups != 0L; groups &= groups - 1L) {
            final int group = Long.numberOfTrailingZeros(groups);
            for (int i = group == 0 ? 0 : ends[group - 1]; i < ends[group]; ++i) {
                final int mask = i << 2;
                if ((masks[mask] & ~p0 | masks[mask + 1] & ~p1 | masks[mask + 2] & p0 | masks[mask + 3] & p1) == 0L) {
                    if (i < 64) open0 |= 1L << i; else open1 |= 1L << i;
                }
            }
        }
        this.open0 = open0;
        this.open1 = open1;
    }

    /** A behaviour of the server runs now. */
    public static void started() {
        if (!Here.now().startsBehaviours) {
            STARTED_ELSEWHERE.getAndIncrement();
        }
    }

    /** {@code Brain.startEachNonRunningBehavior}. */
    public void start(final Brain<E> brain, final Set<Activity> active, final ServerLevel level, final E entity, final long gameTime) {
        final Here here = Here.now();
        here.startsBehaviours = true;
        try {
            this.startOpen(brain, active, level, entity, gameTime);
        } finally {
            here.startsBehaviours = false;
        }
    }

    private void startOpen(final Brain<E> brain, final Set<Activity> active, final ServerLevel level, final E entity, final long gameTime) {
        if (gameTime >= this.wake) {
            this.wakeUp(gameTime);
        }
        final boolean moved = this.groupsAreMixed || this.activities != brain.weft$activityChanges;
        if (moved) {
            this.groupsAreMixed = false;
            this.activities = brain.weft$activityChanges;
            this.groups = this.activeGroups(active);
        }
        if (Weft.VERIFY) Verify.check("brain.plan.groups", this.groups == this.activeGroups(active), active::toString);
        if (moved || this.present0 != brain.weft$bits.present0 || this.present1 != brain.weft$bits.present1) {
            this.open(brain.weft$bits);
        }

        int next = 0;
        while (true) {
            final int i;
            final long left0 = next < 64 ? this.open0 & ~this.asleep0 & -1L << next : 0L;
            if (left0 != 0L) {
                i = Long.numberOfTrailingZeros(left0);
            } else {
                final long left1 = next < 128 ? this.open1 & ~this.asleep1 & (next <= 64 ? -1L : -1L << next) : 0L;
                if (left1 == 0L) {
                    break;
                }
                i = 64 + Long.numberOfTrailingZeros(left1);
            }
            if (Weft.VERIFY) this.verifySkipped(brain, next, i, level, entity, gameTime);
            next = i + 1;

            final BehaviorControl<? super E> behavior = this.all[i];
            if (behavior.getStatus() != Behavior.Status.STOPPED) {
                continue;
            }
            behavior.tryStart(level, entity, gameTime);
            if (behavior.getStatus() == Behavior.Status.RUNNING) {
                if (i < 64) this.running0 |= 1L << i; else this.running1 |= 1L << i;
            }
            final long quiet = behavior.weft$quietUntil();
            if (quiet > gameTime) {
                this.sleep(i, quiet);
            }

            final MemoryBits bits = brain.weft$bits;
            if (bits == null || entity.getBrain() != brain) {
                this.startAll(next, active, level, entity, gameTime);
                return;
            }
            if (this.activities != brain.weft$activityChanges) {
                // the rest of this group goes on, the groups after it follow the new activities
                int group = 0;
                while (this.layout.ends[group] <= i) {
                    ++group;
                }
                this.groups = this.activeGroups(active) & -2L << group | 1L << group;
                this.groupsAreMixed = true;
                this.activities = brain.weft$activityChanges;
                this.open(bits);
            } else if (this.present0 != bits.present0 || this.present1 != bits.present1) {
                this.open(bits);
            }
        }
        if (Weft.VERIFY) this.verifySkipped(brain, next, this.all.length, level, entity, gameTime);
    }

    /**
     * The rest of a tick in which nothing is known about the memories any more: somebody took the map of the brain, or a villager
     * that found or lost its job got a new brain. The behaviours of the old one then look at the memories of the new one.
     */
    private void startAll(final int from, final Set<Activity> active, final ServerLevel level, final E entity, final long gameTime) {
        this.startsSeen = STARTED_ELSEWHERE.get() - 1;
        int begin = 0;
        for (int group = 0; group < this.layout.ends.length; ++group) {
            final int end = this.layout.ends[group];
            if (end > from && (begin < from || active.contains(this.layout.activities[group]))) {
                for (int i = Math.max(begin, from); i < end; ++i) {
                    if (this.all[i].getStatus() == Behavior.Status.STOPPED) {
                        this.all[i].tryStart(level, entity, gameTime);
                    }
                }
            }
            begin = end;
        }
    }

    private void sleep(final int behavior, final long until) {
        if (this.wakes == null) {
            this.wakes = new long[this.all.length];
        }
        this.wakes[behavior] = until;
        this.wake = Math.min(this.wake, until);
        if (behavior < 64) this.asleep0 |= 1L << behavior; else this.asleep1 |= 1L << behavior;
    }

    private void wakeUp(final long gameTime) {
        this.wake = Long.MAX_VALUE;
        this.asleep0 = this.stillAsleep(this.asleep0, 0, gameTime);
        this.asleep1 = this.stillAsleep(this.asleep1, 64, gameTime);
    }

    private long stillAsleep(final long asleep, final int first, final long gameTime) {
        long still = asleep;
        for (long left = asleep; left != 0L; left &= left - 1L) {
            final long until = this.wakes[first + Long.numberOfTrailingZeros(left)];
            if (until <= gameTime) {
                still &= ~(left & -left);
            } else {
                this.wake = Math.min(this.wake, until);
            }
        }
        return still;
    }

    /** {@code Brain.tickEachRunningBehavior}: those that run now, also of activities that are over. */
    public void tickRunning(final ServerLevel level, final E entity, final long gameTime) {
        final int starts = STARTED_ELSEWHERE.get();
        if (this.startsSeen != starts) {
            this.startsSeen = starts;
            this.running0 = this.running1 = -1L;
        }
        // those that stopped meanwhile are found here, and all are found before the first one is ticked
        final long run0 = this.running0 = this.reallyRunning(this.running0 | this.foreign0, 0);
        final long run1 = this.running1 = this.reallyRunning(this.running1 | this.foreign1, 64);
        if (Weft.VERIFY) this.verifyRunning();
        for (long left = run0; left != 0L; left &= left - 1L) {
            this.all[Long.numberOfTrailingZeros(left)].tickOrStop(level, entity, gameTime);
        }
        for (long left = run1; left != 0L; left &= left - 1L) {
            this.all[64 + Long.numberOfTrailingZeros(left)].tickOrStop(level, entity, gameTime);
        }
    }

    private long reallyRunning(final long running, final int first) {
        long really = 0L;
        for (long left = running; left != 0L; left &= left - 1L) {
            final int behavior = first + Long.numberOfTrailingZeros(left);
            if (behavior >= this.all.length) {
                break;
            }
            if (this.all[behavior].getStatus() == Behavior.Status.RUNNING) {
                really |= left & -left;
            }
        }
        return really;
    }

    /** Whether {@code Brain.setActiveActivityToFirstValid} would change nothing, as it did the last time with the same list, memories and activities. */
    public boolean isSettled(final Brain<E> brain, final List<Activity> list) {
        final List<Activity> settled = this.settled;
        if (settled == null || this.settledActivities != brain.weft$activityChanges || this.settled0 != brain.weft$bits.present0
            || this.settled1 != brain.weft$bits.present1 || list.size() != settled.size()) {
            return false;
        }
        for (int i = 0; i < settled.size(); ++i) {
            if (settled.get(i) != list.get(i)) {
                return false;
            }
        }
        return true;
    }

    /** The call changed nothing. */
    public void settle(final Brain<E> brain, final List<Activity> list) {
        this.settled = list instanceof com.google.common.collect.ImmutableList<Activity> ? list : null;
        this.settledActivities = brain.weft$activityChanges;
        this.settled0 = brain.weft$bits.present0;
        this.settled1 = brain.weft$bits.present1;
    }

    /** What the plan leaves out must do nothing when it is asked. */
    private void verifySkipped(final Brain<E> brain, final int from, final int to, final ServerLevel level, final E entity, final long gameTime) {
        for (int i = from; i < to; ++i) {
            int group = 0;
            while (this.layout.ends[group] <= i) {
                ++group;
            }
            final BehaviorControl<? super E> behavior = this.all[i];
            if ((this.groups & 1L << group) != 0L && behavior.getStatus() == Behavior.Status.STOPPED) {
                final long since = ForeignDraws.now();
                final long random = random(level.random);
                final long own = random(entity.getRandom());
                final boolean started = behavior.tryStart(level, entity, gameTime);
                final boolean drew = random != random(level.random);
                final boolean drewOwn = own != random(entity.getRandom());
                final boolean known = brain.weft$bits != null && this.present0 == brain.weft$bits.present0 && this.present1 == brain.weft$bits.present1;
                final java.util.function.Supplier<String> detail = () -> behavior.debugString() + " of " + entity + (started ? " started" : " did not start")
                    + (drew ? ", a random number of the level was drawn" : "") + (drewOwn ? ", one of its own was drawn" : "") + (known ? "" : ", its memories changed");
                if (!started && !drew && known) {
                    ForeignDraws.check(since, "brain.plan.skipped", !drewOwn, detail); // all entities share one source of numbers, also with the threads that make land
                } else {
                    Verify.check("brain.plan.skipped", false, detail);
                }
            }
        }
    }

    private static long random(final RandomSource random) {
        return random instanceof ThreadUnsafeRandom known ? known.weft$value() : 0L;
    }

    private void verifyRunning() {
        for (int i = 0; i < this.all.length; ++i) {
            final int index = i;
            final boolean known = ((i < 64 ? this.running0 : this.running1) & 1L << i) != 0L;
            Verify.check("brain.plan.running", known == (this.all[i].getStatus() == Behavior.Status.RUNNING), () -> this.all[index].debugString() + " is " + this.all[index].getStatus());
        }
    }
}
