package weft.turn;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.minecraft.world.entity.ai.memory.ExpirableValue;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.player.Player;
import sun.misc.Unsafe;

/**
 * The entities that an entity refers to: a target, an owner, a leader, a partner, a leash. Half of all mobs that turns look at are found that way and not by a
 * search. A reference counts whether the next turn is going to use it or not. What a final field
 * refers to is left out: the mob to which a goal belongs.
 */
public final class Links {

    private static final Unsafe UNSAFE;

    static {
        try {
            final Field instance = Unsafe.class.getDeclaredField("theUnsafe");
            instance.setAccessible(true);
            UNSAFE = (Unsafe)instance.get(null);
        } catch (final ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Where the fields are that can refer to an entity. The compiler can not follow reflection, and a turn has no time for it. */
    private static final ClassValue<long[]> FIELDS = new ClassValue<>() {
        @Override
        protected long[] computeValue(final Class<?> type) {
            return fieldsOf(type);
        }
    };

    private Links() {
    }

    /** All of them: its own fields, the goals and the memories of a mob. Can contain the same one twice, removed ones and itself. */
    public static void of(final Entity entity, final List<Entity> into) {
        ofFields(entity, into);
        if (entity instanceof final Mob mob) {
            ofGoals(mob.goalSelector, into);
            ofGoals(mob.targetSelector, into);
        }
        if (entity instanceof final LivingEntity living && living.getBrain().weft$isUsed()) {
            ofMemories(living.getBrain(), into);
        }
    }

    private static final weft.Switch FLAT = weft.Switch.of("links.flat", true);

    /** Where the fields of an entity or a goal are that can refer to an entity. */
    public static long[] fields(final Object object) {
        return FIELDS.get(object.getClass());
    }

    /**
     * Whether a mob refers to somebody else who is still there and is not a player: the same as to look at all that {@link #of} finds. Every turn of many mobs ends with this question, and the answer is
     * mostly no.
     */
    public static boolean refersToSomebody(final Mob mob, final List<Entity> scratch) {
        if (!FLAT.on() || !(mob.goalSelector.weft$set() instanceof final weft.entity.GoalSet goals) || !(mob.targetSelector.weft$set() instanceof final weft.entity.GoalSet targets)) {
            return somebody(mob, scratch);
        }
        final Object[] inGoals = goals.holders();
        final Object[] inTargets = targets.holders();
        if (inGoals == null || inTargets == null) {
            return somebody(mob, scratch);
        }
        boolean found = false;
        for (final long offset : FIELDS.get(mob.getClass())) {
            found |= isSomebody(UNSAFE.getObject(mob, offset), mob);
        }
        found = found || isSomebody(inGoals, goals.fields(), mob) || isSomebody(inTargets, targets.fields(), mob);
        if (!found && mob.getBrain().weft$isUsed()) {
            ofMemories(mob.getBrain(), scratch);
            for (int i = 0; i < scratch.size() && !found; ++i) {
                found = isSomebody(scratch.get(i), mob);
            }
            scratch.clear();
        }
        if (weft.Weft.VERIFY) {
            weft.Verify.check("links.flat", found == somebody(mob, scratch), mob::toString);
        }
        return found;
    }

    private static boolean somebody(final Mob mob, final List<Entity> scratch) {
        of(mob, scratch);
        boolean found = false;
        for (int i = 0; i < scratch.size() && !found; ++i) {
            found = isSomebody(scratch.get(i), mob);
        }
        scratch.clear();
        return found;
    }

    private static boolean isSomebody(final Object[] holders, final long[] offsets, final Mob mob) {
        for (int i = 0; i < holders.length; ++i) {
            if (isSomebody(UNSAFE.getObject(holders[i], offsets[i]), mob)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSomebody(final Object other, final Mob mob) {
        return other instanceof final Entity entity && entity != mob && !(entity instanceof Player) && !entity.isRemoved();
    }

    /** What the fields of an entity or a goal refer to. */
    public static void ofFields(final Object object, final List<Entity> into) {
        for (final long offset : FIELDS.get(object.getClass())) {
            if (UNSAFE.getObject(object, offset) instanceof final Entity other) {
                into.add(other);
            }
        }
    }

    public static void ofGoals(final GoalSelector selector, final List<Entity> into) {
        for (final WrappedGoal goal : selector.weft$set()) {
            ofFields(goal.getGoal(), into);
        }
    }

    /**
     * What the brain remembers. {@code NearestVisibleLivingEntities} is long and mostly not used, its readers call {@link weft.area.Gate#looksAt}. So does whoever reads
     * the list of everybody around, unless a search has just filled it. Lists of players are left out.
     */
    public static void ofMemories(final Brain<?> brain, final List<Entity> into) {
        for (final var memory : brain.weft$memories().entrySet()) {
            final Optional<? extends ExpirableValue<?>> value = memory.getValue();
            if (value.isPresent() && memory.getKey() != MemoryModuleType.NEAREST_LIVING_ENTITIES) {
                ofValue(value.get().getValue(), into, 0);
            }
        }
    }

    /** Everybody that a mob sees, as its last look around has found them. */
    public static void ofSeen(final Brain<?> brain, final List<Entity> into) {
        final Optional<? extends ExpirableValue<?>> seen = brain.weft$memories().get(MemoryModuleType.NEAREST_LIVING_ENTITIES);
        if (seen != null && seen.isPresent() && seen.get().getValue() instanceof final List<?> entities) {
            for (int i = 0, size = entities.size(); i < size; ++i) {
                into.add((Entity)entities.get(i));
            }
        }
    }

    private static void ofValue(final Object value, final List<Entity> into, final int depth) {
        if (value instanceof final Entity entity) {
            into.add(entity);
        } else if (value instanceof final EntityTracker tracker) {
            into.add(tracker.getEntity());
        } else if (value instanceof final WalkTarget walk) {
            ofValue(walk.getTarget(), into, depth);
        } else if (value instanceof final DamageSource source) {
            if (source.getEntity() != null) into.add(source.getEntity());
            if (source.getDirectEntity() != null) into.add(source.getDirectEntity());
        } else if (depth == 0 && value instanceof final Collection<?> collection) {
            for (final Object element : collection) {
                if (!(element instanceof Entity) || element instanceof Player) {
                    return; // all of one kind
                }
                into.add((Entity)element);
            }
        }
    }

    private static long[] fieldsOf(final Class<?> type) {
        final List<Long> offsets = new ArrayList<>();
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            if (current.isHidden() || current.isRecord()) {
                continue; // Unsafe refuses them
            }
            for (final Field field : current.getDeclaredFields()) {
                if ((field.getModifiers() & (Modifier.STATIC | Modifier.FINAL)) == 0 && canBeEntity(field.getType())) {
                    offsets.add(UNSAFE.objectFieldOffset(field));
                }
            }
        }
        return offsets.stream().mapToLong(Long::longValue).toArray();
    }

    private static boolean canBeEntity(final Class<?> type) {
        return Entity.class.isAssignableFrom(type) || type.isInterface() && type.getName().startsWith("net.minecraft.world.entity.");
    }
}
