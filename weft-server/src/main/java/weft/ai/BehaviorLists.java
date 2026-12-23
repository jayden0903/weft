package weft.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.schedule.Activity;
import weft.Verify;

/** The behaviours of a brain in the order in which its nested maps give them. The brain makes new ones after a change. */
public final class BehaviorLists<E extends LivingEntity> {

    /** A plugin can change the inner sets by reflection. After this many questions, two per tick, the arrays are made again. */
    private static final int MAX_USES = 40;

    private final Map<Integer, Map<Activity, Set<BehaviorControl<? super E>>>> source;
    private final int priorities;
    private final Activity[] activities; // per group
    private final BehaviorControl<? super E>[][] groups;
    private final BehaviorControl<? super E>[] all;
    private int uses;

    @SuppressWarnings("unchecked")
    public BehaviorLists(final Map<Integer, Map<Activity, Set<BehaviorControl<? super E>>>> source) {
        final List<Activity> activities = new ArrayList<>();
        final List<BehaviorControl<? super E>[]> groups = new ArrayList<>();
        final List<BehaviorControl<? super E>> all = new ArrayList<>();
        for (final Map<Activity, Set<BehaviorControl<? super E>>> priority : source.values()) {
            for (final Map.Entry<Activity, Set<BehaviorControl<? super E>>> group : priority.entrySet()) {
                activities.add(group.getKey());
                groups.add(group.getValue().toArray(new BehaviorControl[0]));
                all.addAll(group.getValue());
            }
        }
        this.source = source;
        this.priorities = source.size();
        this.activities = activities.toArray(new Activity[0]);
        this.groups = groups.toArray(new BehaviorControl[0][]);
        this.all = all.toArray(new BehaviorControl[0]);
    }

    /** Whether to make new ones: a plugin emptied or replaced the map by reflection, which turns a brain off, or these are old. */
    public boolean outdated(final Map<Integer, Map<Activity, Set<BehaviorControl<? super E>>>> current) {
        return current != this.source || current.size() != this.priorities || ++this.uses > MAX_USES;
    }

    /** {@code Brain.startEachNonRunningBehavior}. A behaviour can change the activity, so each group asks again. */
    public void start(final Set<Activity> active, final ServerLevel level, final E entity, final long gameTime) {
        for (int group = 0; group < this.groups.length; ++group) {
            if (active.contains(this.activities[group])) {
                for (final BehaviorControl<? super E> behavior : this.groups[group]) {
                    if (behavior.getStatus() == Behavior.Status.STOPPED) {
                        behavior.tryStart(level, entity, gameTime);
                    }
                }
            }
        }
    }

    /** {@code Brain.tickEachRunningBehavior}: those that run now, also of activities that are over. */
    @SuppressWarnings("unchecked")
    public void tickRunning(final ServerLevel level, final E entity, final long gameTime) {
        BehaviorControl<? super E>[] running = null;
        int count = 0;
        for (final BehaviorControl<? super E> behavior : this.all) {
            if (behavior.getStatus() == Behavior.Status.RUNNING) {
                if (running == null) {
                    running = new BehaviorControl[8];
                } else if (count == running.length) {
                    running = java.util.Arrays.copyOf(running, count * 2);
                }
                running[count++] = behavior;
            }
        }
        for (int i = 0; i < count; ++i) {
            running[i].tickOrStop(level, entity, gameTime);
        }
    }

    public void verify(final Map<Integer, Map<Activity, Set<BehaviorControl<? super E>>>> current) {
        int group = 0;
        int behavior = 0;
        boolean same = true;
        for (final Map<Activity, Set<BehaviorControl<? super E>>> priority : current.values()) {
            for (final Map.Entry<Activity, Set<BehaviorControl<? super E>>> entry : priority.entrySet()) {
                same &= group < this.groups.length && this.activities[group] == entry.getKey() && this.groups[group].length == entry.getValue().size();
                int index = 0;
                for (final BehaviorControl<? super E> real : entry.getValue()) {
                    same = same && this.groups[group][index++] == real && this.all[behavior++] == real;
                }
                ++group;
            }
        }
        Verify.check("brain.groups", same && group == this.groups.length && behavior == this.all.length, () -> "behaviours changed: " + current);
    }
}
