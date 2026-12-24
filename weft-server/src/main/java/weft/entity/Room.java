package weft.entity;

import ca.spottedleaf.moonrise.patches.collisions.CollisionUtil;
import javax.annotation.Nullable;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * Items and experience orbs ask in every turn whether they are stuck in something, with {@code Level.noCollision}. Nearly always there is air around them and at
 * most a full block below, which {@link Surroundings} and {@link Crowd} know without a look at the world.
 */
public final class Room {

    public static final Switch SWITCH = Switch.of("itemroom", true);

    private Room() {
    }

    /**
     * {@code Level.noCollision(entity, box)}.
     *
     * @param asking who asks, the box is at its place
     * @param entity what Paper passes on, null for orbs
     */
    public static boolean noCollision(final Entity asking, @Nullable final Entity entity, final AABB box) {
        if (SWITCH.on() && Surroundings.SWITCH.on() && isFree(asking, box) && Crowd.hasNoObstacle(asking, box)) {
            if (Weft.VERIFY) {
                Verify.check("item.room", asking.level().noCollision(entity, box), () -> asking + " " + box);
            }
            return true;
        }
        return asking.level().noCollision(entity, box);
    }

    /** Whether there are only blocks without a shape in the box, and full blocks that touch it from outside. */
    private static boolean isFree(final Entity asking, final AABB box) {
        final int minX = Mth.floor(box.minX - CollisionUtil.COLLISION_EPSILON);
        final int minY = Mth.floor(box.minY - CollisionUtil.COLLISION_EPSILON);
        final int minZ = Mth.floor(box.minZ - CollisionUtil.COLLISION_EPSILON);
        final int maxX = Mth.floor(box.maxX + CollisionUtil.COLLISION_EPSILON);
        final int maxY = Mth.floor(box.maxY + CollisionUtil.COLLISION_EPSILON);
        final int maxZ = Mth.floor(box.maxZ + CollisionUtil.COLLISION_EPSILON);
        // one block more on each side, for shapes that leave their block
        if (asking.weft$classInfo.standsOnFluids() || !Surroundings.isPassive(asking, minX - 1, minY - 1, minZ - 1, maxX + 1, maxY + 1, maxZ + 1)) {
            return false;
        }
        for (int y = minY; y <= maxY; ++y) {
            for (int z = minZ; z <= maxZ; ++z) {
                for (int x = minX; x <= maxX; ++x) {
                    if (!Surroundings.hasPlainSpeed(asking, x, y, z)
                        || Surroundings.isSolid(asking, x, y, z) && CollisionUtil.voxelShapeIntersect(box, x, y, z, x + 1.0, y + 1.0, z + 1.0)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }
}
