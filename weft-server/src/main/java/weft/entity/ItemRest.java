package weft.entity;

import net.kyori.adventure.util.TriState;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.Vec3;
import weft.Switch;

/**
 * Items that lie on the ground. Every turn pulls them down, and every fourth one runs a whole movement to find out that the ground
 * is still there. What comes out of it is known after the first time, see {@link CartRest}: only the movement, the age and the
 * pickup delay are different, and those follow from numbers that the item has itself.
 *
 * <p>State of the kind "a cache that is right for its key", in fields of the item. Written only after a turn of the original code.</p>
 */
public final class ItemRest {

    public static final Switch SWITCH = Switch.of("itemrest", true, DataMirror.SWITCH); // which tells of each change of the entity data

    /** An item that slides less than that per tick stays on its position, which is rounded to 1/4096 of a block, and is not stopped by a wall. */
    private static final double STILL = 1.0E-5;
    /** Three ticks of gravity and one more, see {@code ItemEntity.tick}. */
    private static final double MAX_PULL = 0.2;
    /** Items look for others to merge with after that many ticks. */
    private static final int MERGE = 40;

    private ItemRest() {
    }

    /** Whether {@code ItemEntity.weft$lie} does what {@code tick} would do. */
    public static boolean isAtRest(final ItemEntity item) {
        final Vec3 movement = item.getDeltaMovement();
        return item.weft$quiet && item.weft$lies() && item.tickCount % MERGE != 0 && isStill(movement) && SWITCH.on()
            && (!isMoveTurn(item) || movement.y <= 0.0 && movement.y > 0.05 - MAX_PULL)
            && item.frictionState == TriState.NOT_SET && !item.weft$stack.isEmpty() && item.weft$isYoung() && item.level() instanceof final ServerLevel level
            && item.weft$restGate == WorldGate.of(level) && Surroundings.knows(item, Surroundings.RESTS)
            && Crowd.hasNoObstacleBelow(item, MAX_PULL);
    }

    private static boolean isStill(final Vec3 movement) {
        return Math.abs(movement.x) < STILL && Math.abs(movement.z) < STILL;
    }

    /** In the other turns the item does not move at all. */
    public static boolean isMoveTurn(final ItemEntity item) {
        return (item.tickCount + item.getId()) % 4 == 0;
    }

    /** Before a turn of the original code. Returns what {@link #learn} needs, or 0 if there is nothing to learn. */
    public static long observe(final ItemEntity item) {
        if (!isMoveTurn(item) || item.tickCount % MERGE == 0 || !item.weft$lies() || !isStill(item.getDeltaMovement()) || !SWITCH.on() || !Surroundings.SWITCH.on()
            || item.getClass() != ItemEntity.class || !(item.level() instanceof final ServerLevel level) || Surroundings.knows(item, Surroundings.RESTS) && item.weft$quiet && item.weft$restGate == WorldGate.of(level)
            || Fluids.observe(item) < 0) {
            return 0L;
        }
        Surroundings.forget(item, Surroundings.RESTS); // it was quiet then, but may be different now
        item.weft$quiet = true;
        item.weft$restGate = WorldGate.of(level);
        return 1L << 32 | Surroundings.changes(item) & 0xFFFFFFFFL;
    }

    /**
     * After the turn.
     *
     * @param expected the movement that {@code ItemEntity.weft$lie} would have left
     */
    public static void learn(final ItemEntity item, final long observed, final int place, final Vec3 expected) {
        if (!item.weft$quiet || item.weft$place != place || item.isRemoved() || !item.weft$lies() || !item.verticalCollision || !item.verticalCollisionBelow || item.horizontalCollision
            || item.isOnFire() || item.isNoGravity() || !item.getDeltaMovement().equals(expected) || item.frictionState != TriState.NOT_SET
            || (int) observed != Surroundings.changes(item)
            || (Surroundings.facts(item) & (Surroundings.PASSIVE | Surroundings.FLUIDS | Surroundings.DRY)) != (Surroundings.PASSIVE | Surroundings.FLUIDS | Surroundings.DRY)
            || item.isEyeInFluid(FluidTags.WATER) || item.isEyeInFluid(FluidTags.LAVA) || !Rest.isPlainBelow(item)
            || !Crowd.hasNoObstacleBelow(item, MAX_PULL)) { // it may lie on a boat, and nobody would tell the item when that is gone
            return;
        }
        Surroundings.remember(item, Surroundings.RESTS);
    }
}
