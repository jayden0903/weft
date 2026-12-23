package weft.entity;

import java.util.Optional;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import weft.Switch;
import weft.Verify;

/**
 * An entity whose feet are exactly on top of a full block. Gravity pulls every idle mob against the ground in every tick,
 * and the block below the middle of its box alone decides what happens. No other block has to be read for it.
 */
public final class Standing {

    public static final Switch SWITCH = Switch.of("standing", true);

    /** Far more than the 1.0E-7 that the collision code allows for rounding. */
    static final double MARGIN = 1.0E-3;

    private Standing() {
    }

    /**
     * Whether {@code Entity.collide} turns a movement straight down into none. The block below the middle of the box
     * stops it at 0.0. Whatever else is in the way can not change that: the bottom of the entity is the highest place where a
     * downwards movement ends, and nothing that begins above its head is searched.
     *
     * <p>Not for boats and minecarts: they ask every neighbour whether it can be pushed, which remembers the ladder that it
     * is on, and minecarts with the experimental movement fall through the block below a rail.</p>
     */
    public static boolean stopsFall(final Entity entity, final double movementY) {
        if (movementY < -MARGIN && Surroundings.SWITCH.on() && Surroundings.knows(entity, Surroundings.STANDS)) {
            return true;
        }
        if (entity.moonrise$isHardColliding()) {
            return false;
        }
        final AABB box = entity.getBoundingBox();
        final int y = Mth.floor(box.minY);
        if (y != box.minY || !(movementY < -MARGIN) || !(entity.level() instanceof ServerLevel level)
            || !(box.maxX - box.minX > MARGIN && box.maxZ - box.minZ > MARGIN && box.maxY - box.minY > MARGIN)) {
            return false;
        }
        final int x = Mth.floor((box.minX + box.maxX) * 0.5);
        final int z = Mth.floor((box.minZ + box.maxZ) * 0.5);
        if (Surroundings.SWITCH.on() && Surroundings.isSolid(entity, x, y - 1, z)) {
            Surroundings.remember(entity, Surroundings.STANDS);
            return true;
        }
        return isFullCube(level, x, y - 1, z);
    }

    /**
     * The answer of {@code Level.findSupportingBlock} for the slice below the feet if it is the block below the entity,
     * otherwise null. The search wants the block with the center closest to the position. In the layer below the feet that is
     * the block below the position, every other layer is farther away or, in the layer of the feet, just as far away.
     * There only a block that reaches below its own space can touch the slice.
     */
    @Nullable
    public static Optional<BlockPos> supportingBlock(final Level world, final Entity entity, final AABB slice) {
        final Vec3 pos = entity.position();
        final int x = Mth.floor(pos.x);
        final int y = Mth.floor(pos.y);
        final int z = Mth.floor(pos.z);
        // away from the edges of the block, there two blocks are equally close
        final double inX = pos.x - x;
        final double inZ = pos.z - z;
        // the slice has to contain the position and to reach into the block by more than the 1.0E-7 of the collision code
        final boolean below = y == pos.y && slice.maxY == pos.y && slice.maxY - slice.minY > 5.0E-7
            && inX > MARGIN && inX < 1.0 - MARGIN && inZ > MARGIN && inZ < 1.0 - MARGIN
            && slice.minX <= pos.x && slice.maxX >= pos.x && slice.minZ <= pos.z && slice.maxZ >= pos.z
            && slice.maxX - slice.minX > MARGIN && slice.maxZ - slice.minZ > MARGIN;
        if (!below || !(world instanceof ServerLevel level)) {
            return null;
        }
        final boolean known = Surroundings.SWITCH.on() && Surroundings.isSolid(entity, x, y - 1, z) && Surroundings.isInsideItsBlock(entity, x, y, z);
        if (!known && (!isFullCube(level, x, y - 1, z) || level.weft$chunk(x >> 4, z >> 4).getBlockState(x, y, z).hasLargeCollisionShape())) {
            return null;
        }
        final Optional<BlockPos> last = entity.mainSupportingBlockPos;
        final boolean same = last.isPresent() && last.get().getX() == x && last.get().getY() == y - 1 && last.get().getZ() == z;
        final Optional<BlockPos> support = same ? last : Optional.of(new BlockPos(x, y - 1, z));
        if (known && slice.minX == entity.getBoundingBox().minX && slice.minZ == entity.getBoundingBox().minZ) {
            Surroundings.rememberSupport(entity, support);
        }
        return support;
    }

    public static void verifySupport(final Entity entity) {
        final AABB box = entity.getBoundingBox();
        Verify.check("standing.still", entity.mainSupportingBlockPos.isPresent()
            && entity.mainSupportingBlockPos.equals(entity.level().weft$searchSupportingBlock(entity, new AABB(box.minX, box.minY - 1.0E-6, box.minZ, box.maxX, box.minY, box.maxZ))), entity::toString);
    }

    /** Whether the search for the block below an entity on the ground would find {@code mainSupportingBlockPos}. */
    public static boolean isStillSupported(final Entity entity) {
        return SWITCH.on() && Surroundings.SWITCH.on() && Surroundings.isSupported(entity);
    }

    private static boolean isFullCube(final ServerLevel level, final int x, final int y, final int z) {
        final LevelChunk chunk = level.weft$chunk(x >> 4, z >> 4);
        return chunk != null && chunk.getBlockState(x, y, z).weft$fullCube;
    }
}
