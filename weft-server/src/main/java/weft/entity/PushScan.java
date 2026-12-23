package weft.entity;

import ca.spottedleaf.moonrise.common.PlatformHooks;
import ca.spottedleaf.moonrise.patches.chunk_system.level.ChunkSystemLevel;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import weft.Switch;

/**
 * The entities that one entity pushes, for {@code LivingEntity.pushEntities}. Two differences to one search with a
 * predicate, both without an effect on the result:
 * <ul>
 * <li>The boxes are tested first. Most mobs touch nobody, then teams and game rules do not matter.</li>
 * <li>The predicate only runs until enough entities have passed to decide everything. In a packed farm every animal
 * touches hundreds of others, but pushes at most {@code max-entity-collisions} of them.</li>
 * </ul>
 * The order is the one of the search. Main thread only.
 */
public final class PushScan {

    public static final Switch SWITCH = Switch.of("push", true);

    // new lists every time: a list that is kept lives in the old generation, where every write of a reference costs a barrier
    private final List<Entity> touching;
    private final List<Entity> passed = new ArrayList<>();
    private int next;
    private int nonPassengers;

    private PushScan(final List<Entity> touching) {
        this.touching = touching;
    }

    /** Everybody whose box intersects the one of the entity, or null if there is nobody. */
    @Nullable
    public static PushScan of(final ServerLevel level, final Entity entity) {
        if (Crowd.SWITCH.on() && entity.weft$crowd != null && entity.weft$crowd.isAlone(entity) && level.dragonParts().isEmpty()) {
            return null;
        }
        final List<Entity> touching = new ArrayList<>();
        ((ChunkSystemLevel)level).moonrise$getEntityLookup().getEntities(entity, entity.getBoundingBox(), touching, null);
        PlatformHooks.get().addToGetEntities(level, entity, entity.getBoundingBox(), null, touching);
        return touching.isEmpty() ? null : new PushScan(touching);
    }

    /** How many entities touch, whether they pass or not. */
    public int touching() {
        return this.touching.size();
    }

    /** The entities that pass, at least the first {@code count} of them. The same list every time. */
    public List<Entity> first(final int count, final Predicate<Entity> pushable) {
        while (this.passed.size() < count && this.next < this.touching.size()) {
            this.testNext(pushable);
        }
        return this.passed;
    }

    /** Whether at least {@code count} of the entities that pass are no passengers. */
    public boolean hasNonPassengers(final int count, final Predicate<Entity> pushable) {
        while (this.nonPassengers < count && this.next < this.touching.size()) {
            this.testNext(pushable);
        }
        return this.nonPassengers >= count;
    }

    private void testNext(final Predicate<Entity> pushable) {
        final Entity entity = this.touching.get(this.next++);
        if (pushable.test(entity)) {
            this.passed.add(entity);
            if (!entity.isPassenger()) {
                ++this.nonPassengers;
            }
        }
    }

    /**
     * The predicate remembers the ladder or trapdoor that an entity is on ({@code getLastClimbablePos}), this does it for the
     * entities that it was not asked about. It happens in {@code isCollidable}, the first thing that the predicate calls.
     */
    public void finish(final Predicate<Entity> pushable, final boolean ignoreClimbing) {
        for (final int size = this.touching.size(); this.next < size; ++this.next) {
            final Entity entity = this.touching.get(this.next);
            if (!entity.weft$classInfo.serverClass()) {
                pushable.test(entity);
            } else if (!ignoreClimbing && !entity.isSpectator()) {
                entity.isCollidable(false);
            }
        }
    }
}
