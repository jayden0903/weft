package weft.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.animal.FlyingAnimal;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * Entities that stay where they are. More than half of all mobs just stand on a block: gravity pulls them down, the block stops
 * them, and the next tick finds everything as it was. The original code computes that with two dozen virtual calls and block
 * reads. Here it is known that nothing but a few fields of the entity can come out of it.
 *
 * <p>Relies on the facts that {@link Surroundings} keeps for an entity at the same place among the same blocks.</p>
 */
public final class Rest {

    public static final Switch SWITCH = Switch.of("rest", true);

    /** More than that would be a fall, not gravity. Also excludes everything that is not a number. */
    private static final double MAX_PULL = 1.0;

    private static final ClassValue<Boolean> PLAIN_GROUND = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            return ClassInfo.declaredBy(type, Block.class, "stepOn", Level.class, BlockPos.class, BlockState.class, Entity.class)
                && ClassInfo.declaredBy(type, Block.class, "updateEntityMovementAfterFallOn", BlockGetter.class, Entity.class);
        }
    };

    private Rest() {
    }

    /** Whether {@code travelInAir} and everything it calls are the methods of {@link LivingEntity} for this class. */
    static boolean hasPlainTravel(final Class<?> type) {
        return LivingEntity.class.isAssignableFrom(type) && !FlyingAnimal.class.isAssignableFrom(type) && hasPlainMove(type)
            && ClassInfo.declaredBy(type, LivingEntity.class, "onClimbable")
            && ClassInfo.declaredBy(type, Entity.class, "moveRelative", float.class, Vec3.class)
            && ClassInfo.declaredBy(type, Entity.class, "getBlockPosBelowThatAffectsMyMovement");
    }

    /** The same for {@code Entity.move}. */
    static boolean hasPlainMove(final Class<?> type) {
        return ClassInfo.isVanilla(type) && LivingEntity.class.isAssignableFrom(type)
            && ClassInfo.declaredBy(type, Entity.class, "move", MoverType.class, Vec3.class)
            && ClassInfo.declaredBy(type, Entity.class, "setDeltaMovement", Vec3.class)
            && ClassInfo.declaredBy(type, Entity.class, "maybeBackOffFromEdge", Vec3.class, MoverType.class)
            && ClassInfo.declaredBy(type, Entity.class, "isFlapping")
            && ClassInfo.declaredBy(type, LivingEntity.class, "checkFallDamage", double.class, boolean.class, BlockState.class, BlockPos.class)
            && ClassInfo.declaredBy(type, LivingEntity.class, "getBlockSpeedFactor");
    }

    /**
     * Whether {@code travel} leaves an entity that is not controlled by a player exactly where it is, with nothing but
     * {@code LivingEntity.weft$stay} and gravity as its result.
     */
    public static boolean staysOnGround(final LivingEntity entity, final Vec3 input) {
        final Vec3 movement = entity.getDeltaMovement();
        return movement.y < -Standing.MARGIN && movement.y > -MAX_PULL && movement.x == 0.0 && movement.z == 0.0
            && entity.weft$classInfo.plainTravel() && input.lengthSqr() < 1.0E-7
            && (Surroundings.facts(entity) & (Surroundings.FLUIDS | Surroundings.WET)) == Surroundings.FLUIDS && isOnPlainGround(entity)
            && entity.weft$isUnhindered() && entity.weft$hasNoEffects() && !entity.isFallFlying()
            && !entity.isRemoved(); // a mob that was converted in this turn still travels, but then the ground does not stop it
    }

    /**
     * Whether {@code Entity.move} for no movement at all changes nothing but {@code Entity.weft$stay}. It would put the entity
     * back to where it is, so the box has to be the one that belongs to the position.
     */
    public static boolean staysInPlace(final Entity entity, final MoverType type, final Vec3 movement) {
        if (movement.x != 0.0 || movement.y != 0.0 || movement.z != 0.0 || type != MoverType.SELF || movement != entity.getDeltaMovement()
            || !entity.weft$classInfo.plainMove() || !Surroundings.SWITCH.on() || !Surroundings.knows(entity, Surroundings.FLUIDS) || !entity.weft$isUnhindered()
            || !entity.weft$isAfloat()) {
            return false;
        }
        if (!Surroundings.knows(entity, Surroundings.CENTERED)) {
            if (!entity.getBoundingBox().equals(entity.weft$boxAtPosition())) {
                return false;
            }
            Surroundings.remember(entity, Surroundings.CENTERED);
        }
        return true;
    }

    /** Whether to set this movement would only replace the object by another one with the same values. */
    public static boolean keepsMovement(final Entity entity, final Vec3 movement, final double x, final double y, final double z) {
        return SWITCH.on() && entity.weft$classInfo.plainMove() && isSame(movement.x, x) && isSame(movement.y, y) && isSame(movement.z, z);
    }

    /** 0.0 and -0.0 are different here. */
    private static boolean isSame(final double a, final double b) {
        return Double.doubleToRawLongBits(a) == Double.doubleToRawLongBits(b);
    }

    /**
     * Whether the entity stands on a full block that does nothing when somebody steps on it or falls on it, and is not on a ladder
     * or the like. Learns that from the facts that the original code has found out.
     */
    public static boolean isOnPlainGround(final Entity entity) {
        if (!Surroundings.SWITCH.on() || !Surroundings.isSupported(entity)) {
            return false;
        }
        if (Surroundings.knows(entity, Surroundings.PLAIN_GROUND)) {
            if (Weft.VERIFY) Verify.check("rest.plain", isPlain(entity.level().getBlockState(entity.getOnPosLegacy()), entity.level().getBlockState(entity.blockPosition())), entity::toString);
            return true;
        }
        final BlockPos feet = entity.blockPosition();
        final BlockPos ground = entity.mainSupportingBlockPos.get();
        final BlockState below = Surroundings.state(entity, ground.getX(), ground.getY(), ground.getZ());
        final BlockState inside = Surroundings.state(entity, feet.getX(), feet.getY(), feet.getZ());
        if (below == null || inside == null || inside != entity.getInBlockState() || !Surroundings.knows(entity, Surroundings.STANDS) || !isPlain(below, inside)) {
            return false;
        }
        Surroundings.remember(entity, Surroundings.PLAIN_GROUND);
        return true;
    }

    /** Whether the block that {@code Entity.move} takes for the ground does nothing when somebody steps on it or falls on it. */
    static boolean isPlainBelow(final Entity entity) {
        return PLAIN_GROUND.get(entity.level().getBlockState(entity.getOnPosLegacy()).getBlock().getClass());
    }

    private static boolean isPlain(final BlockState below, final BlockState inside) {
        return PLAIN_GROUND.get(below.getBlock().getClass()) && Surroundings.isNotClimbable(inside);
    }

    /** Runs the original code and compares its result with the one that {@code LivingEntity.travel} takes instead. */
    public static void verify(final LivingEntity entity, final Vec3 expected, final Runnable original) {
        final int place = entity.weft$place;
        final float moveDist = entity.moveDist;
        final var support = entity.mainSupportingBlockPos;
        original.run();
        Verify.check("rest.ground", entity.getDeltaMovement().equals(expected) && place == entity.weft$place && moveDist == entity.moveDist
            && support == entity.mainSupportingBlockPos && entity.onGround && entity.verticalCollision && entity.verticalCollisionBelow
            && !entity.horizontalCollision && !entity.minorHorizontalCollision && entity.fallDistance == 0.0F
            && entity.getLastClimbablePos().isEmpty(), () -> entity + " " + expected + " " + entity.getDeltaMovement());
    }

    /** The same for {@code Entity.weft$stay}, after the original code. */
    public static void verifyInPlace(final Entity entity, final int place, final float moveDist, final Vec3 movement) {
        Verify.check("rest.place", entity.getDeltaMovement().equals(movement) && place == entity.weft$place && moveDist == entity.moveDist
            && entity.weft$isAfloat() && !entity.horizontalCollision && !entity.minorHorizontalCollision && entity.fallDistance == 0.0F, () -> entity + " " + movement + " -> " + entity.getDeltaMovement()
            + ", box " + (place == entity.weft$place) + ", walked " + moveDist + " -> " + entity.moveDist + ", afloat " + entity.weft$isAfloat()
            + ", collision " + entity.horizontalCollision + entity.minorHorizontalCollision + ", fall " + entity.fallDistance);
    }
}
