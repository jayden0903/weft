package weft.entity;

import javax.annotation.Nullable;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * Looks at the distance before anything else when a mob searches a target. {@link TargetingConditions#test} does it near the end,
 * after the selector and the combat and team checks, but every check has to pass, so the order only matters for checks that do
 * something else as well. The last one, the line of sight, is not reached for a target out of range in either order.
 *
 * <p>Selectors have to be declared free of side effects, see {@link TargetingConditions#weft$pure}: that of the endermen calls
 * an event for every player of the world, so it only counts as one while nobody listens to that event. The other checks are methods of the two entities, which plugins can override; those of
 * the server have no side effects.</p>
 */
public final class Targeting {

    public static final Switch SWITCH = Switch.of("targeting", true);
    /** No distance is too far. */
    public static final double UNLIMITED = Double.POSITIVE_INFINITY;

    private Targeting() {
    }

    /** The squared distance beyond which no target can pass, or {@link #UNLIMITED} if every target has to be tested. */
    public static double limit(final TargetingConditions conditions, @Nullable final LivingEntity source) {
        return SWITCH.on() && source != null && source.weft$classInfo.serverClass() ? conditions.weft$maxRangeSqr() : UNLIMITED;
    }

    public static boolean isBeyond(
        final double limit, final TargetingConditions conditions, final ServerLevel level, final LivingEntity source, final LivingEntity target
    ) {
        if (limit == UNLIMITED || !target.weft$classInfo.serverClass() || !(source.distanceToSqr(target.getX(), target.getY(), target.getZ()) > limit)) {
            return false;
        }
        if (Weft.VERIFY) {
            Verify.check("targeting.range", !conditions.test(level, source, target), () -> source + " and " + target);
        }
        return true;
    }

    /** Whether all of these are null or objects of the server's own classes (also lambdas), whose code is known. */
    public static boolean isServerCode(final Object... functions) {
        for (final Object function : functions) {
            // libraries have the server's class loader too, and combine predicates of plugins
            if (function != null && !(ClassInfo.isVanilla(function.getClass()) && function.getClass().getName().startsWith("net.minecraft."))) {
                return false;
            }
        }
        return true;
    }
}
