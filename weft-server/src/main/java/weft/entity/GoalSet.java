package weft.entity;

import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import java.util.Arrays;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.ai.GoalDraws;

/**
 * The goals of a {@code GoalSelector}, which walks over them three times per tick, together with an array of them in the
 * same order.
 */
public final class GoalSet extends ObjectLinkedOpenHashSet<WrappedGoal> {

    public static final Switch SWITCH = Switch.of("goals", true);

    private static final WrappedGoal[] NONE = new WrappedGoal[0];

    /** Changes with every insertion and with every removal. */
    private int version;
    /** Who else wants to know. */
    @Nullable
    private GoalDraws draws;
    private WrappedGoal[] array = NONE;
    private int arrayVersion;

    public static Set<WrappedGoal> create() {
        return SWITCH.enabled() ? new GoalSet() : new ObjectLinkedOpenHashSet<>();
    }

    /** The goals in iteration order. Do not modify: a change of the set makes a new array. */
    public WrappedGoal[] array() {
        if (this.arrayVersion != this.version || this.array.length != this.size) {
            this.array = this.toArray(NONE);
            this.arrayVersion = this.version;
        }
        if (Weft.VERIFY) {
            Verify.check("goals.array", Arrays.equals(this.array, this.toArray(NONE)), () -> Arrays.toString(this.array) + " and " + this);
        }
        return this.array;
    }

    /** The goals that have fields for entities, once for each of these, and where they are. Whom they refer to changes at any time, but not that. */
    @Nullable
    private Object[] holders;
    private long[] offsets;
    @Nullable
    private WrappedGoal[] heldBy;

    /** For {@link weft.turn.Links}: the goals and the fields of them that can refer to an entity, or null if a goal says itself what it wraps. {@link #fields} belongs to it. */
    @Nullable
    public Object[] holders() {
        final WrappedGoal[] goals = this.array();
        if (this.heldBy != goals) {
            final java.util.List<Object> holders = new java.util.ArrayList<>();
            final it.unimi.dsi.fastutil.longs.LongArrayList offsets = new it.unimi.dsi.fastutil.longs.LongArrayList();
            boolean plain = true;
            for (final WrappedGoal goal : goals) {
                plain &= goal.getClass() == WrappedGoal.class;
                for (final long offset : weft.turn.Links.fields(goal.getGoal())) {
                    holders.add(goal.getGoal());
                    offsets.add(offset);
                }
            }
            this.holders = plain ? holders.toArray() : null;
            this.offsets = offsets.toLongArray();
            this.heldBy = goals;
        }
        return this.holders;
    }

    public long[] fields() {
        return this.offsets;
    }

    public void reportTo(final GoalDraws draws) {
        this.draws = draws;
    }

    private void changed() {
        ++this.version;
        if (this.draws != null) {
            this.draws.goalsChanged();
        }
    }

    @Override
    public ObjectListIterator<WrappedGoal> iterator() {
        return new Walk(super.iterator());
    }

    @Override
    public ObjectListIterator<WrappedGoal> iterator(final WrappedGoal from) {
        return new Walk(super.iterator(from));
    }

    /** The removals of the set's own iterator do not use {@link #remove}. */
    private final class Walk implements ObjectListIterator<WrappedGoal> {

        private final ObjectListIterator<WrappedGoal> walk;

        private Walk(final ObjectListIterator<WrappedGoal> walk) {
            this.walk = walk;
        }

        @Override
        public boolean hasNext() {
            return this.walk.hasNext();
        }

        @Override
        public WrappedGoal next() {
            return this.walk.next();
        }

        @Override
        public boolean hasPrevious() {
            return this.walk.hasPrevious();
        }

        @Override
        public WrappedGoal previous() {
            return this.walk.previous();
        }

        @Override
        public int nextIndex() {
            return this.walk.nextIndex();
        }

        @Override
        public int previousIndex() {
            return this.walk.previousIndex();
        }

        @Override
        public void remove() {
            GoalSet.this.changed();
            this.walk.remove();
        }
    }

    /** Whether the set changed since {@code goals} was taken from it. */
    public boolean changedSince(final WrappedGoal[] goals) {
        return goals != this.array || this.arrayVersion != this.version || goals.length != this.size;
    }

    /**
     * What is left of a walk over {@code goals} after the goal at {@code index} changed the set, as with the set's iterator:
     * that one already knows its next goal and follows the links from there, also to goals that were added at the end.
     * (If the next goal itself was removed, the iterator's result depends on hash codes. Here the walk goes on with the
     * first later one that is still there.)
     */
    public WrappedGoal[] rest(final WrappedGoal[] goals, final int index) {
        final WrappedGoal[] now = this.array();
        for (int i = index + 1; i < goals.length; ++i) {
            for (int j = 0; j < now.length; ++j) {
                if (now[j] == goals[i]) {
                    return Arrays.copyOfRange(now, j, now.length);
                }
            }
        }
        return NONE;
    }

    @Override
    public boolean add(final WrappedGoal goal) {
        this.changed();
        return super.add(goal);
    }

    @Override
    public WrappedGoal addOrGet(final WrappedGoal goal) {
        this.changed();
        return super.addOrGet(goal);
    }

    @Override
    public boolean addAndMoveToFirst(final WrappedGoal goal) {
        this.changed();
        return super.addAndMoveToFirst(goal);
    }

    @Override
    public boolean addAndMoveToLast(final WrappedGoal goal) {
        this.changed();
        return super.addAndMoveToLast(goal);
    }

    @Override
    public boolean remove(final Object goal) {
        this.changed();
        return super.remove(goal);
    }

    @Override
    public WrappedGoal removeFirst() {
        this.changed();
        return super.removeFirst();
    }

    @Override
    public WrappedGoal removeLast() {
        this.changed();
        return super.removeLast();
    }

    @Override
    public void clear() {
        this.changed();
        super.clear();
    }
}
