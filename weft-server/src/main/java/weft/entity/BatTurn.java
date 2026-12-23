package weft.entity;

import ca.spottedleaf.moonrise.common.util.ThreadUnsafeRandom;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.bukkit.event.world.GenericGameEvent;
import weft.Switch;

/**
 * The turn of a bat in the air. A bat flies all the time, in most turns through nothing but air, and then the thirty methods of its
 * turn come down to a few random numbers, a movement by exactly the speed, and some counters: no fluid, no wall, nobody to push,
 * nothing to stand on. {@code Bat.weft$fly} computes that in one piece.
 *
 * <p>It needs a bat that the last turn left as such a turn does ({@code Mob.weft$settled}, found out after a turn of the original
 * code), whose data and controls nobody has touched since ({@code Entity.weft$quiet}), and free blocks around the way. If anything is
 * different, the original code runs, from the same random numbers.</p>
 *
 * <p>State of the kind "a field of the entity itself".</p>
 */
public final class BatTurn {

    public static final Switch SWITCH = Switch.of("batturn", true);

    private BatTurn() {
    }

    /** Null if it is not one whose numbers can be taken back. */
    @Nullable
    public static ThreadUnsafeRandom generator(final RandomSource random) {
        return random instanceof final ThreadUnsafeRandom own ? own : null;
    }

    /** Whether a plugin hears the wings, it could change the movement. */
    public static boolean isHeardByPlugins() {
        return GenericGameEvent.getHandlerList().getRegisteredListeners().length != 0;
    }

    /**
     * Whether a box touches nothing but blocks without a collision shape, a fluid and an effect, and is not at the world border. It has
     * to contain the boxes of the entity before, on and after the way.
     */
    public static boolean isClear(final Entity entity, final double minX, final double minY, final double minZ, final double maxX, final double maxY, final double maxZ) {
        return Surroundings.SWITCH.on() && Surroundings.isClear(entity, minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** See {@link #isStillEmpty}; 0 if the block is not empty, or if that has to be asked every time. */
    public static long stampIfEmpty(final ServerLevel level, final BlockPos pos) {
        return Surroundings.stampIfEmpty(level, pos);
    }

    public static boolean isStillEmpty(final BlockPos pos, final long stamp) {
        return Surroundings.blockStamp(pos) == stamp;
    }

    /** Whether the block half a block below the feet does not slow the entity down. */
    public static boolean isPlainBelow(final Entity entity, final Vec3 position) {
        return Surroundings.hasPlainSpeed(entity, Mth.floor(position.x), Mth.floor(position.y - 0.500001F), Mth.floor(position.z));
    }

    /** The state of a block that {@link #isClear} has looked at if it is some kind of air, otherwise null. */
    @Nullable
    public static BlockState air(final Entity entity, final int x, final int y, final int z) {
        final BlockState state = Surroundings.state(entity, x, y, z);
        return state != null && state.isAir() ? state : null;
    }
}
