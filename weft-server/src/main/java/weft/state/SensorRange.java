package weft.state;

import net.minecraft.world.entity.ai.targeting.TargetingConditions;

/**
 * The conditions with which the sensors and behaviours of brains look at others, for one range. Paper has one set for all brains, and
 * a sensor changes its range before it looks. So a behaviour uses the range of whichever brain had a sensor running last. While several threads
 * tick, each has a set of its own, see {@link TurnState#sensors}.
 */
public final class SensorRange {

    public final double range;
    public final TargetingConditions seen;
    public final TargetingConditions attackTarget;
    public final TargetingConditions attackable;
    public final TargetingConditions attackableTarget;
    public final TargetingConditions attackableBehindWalls;
    public final TargetingConditions attackableTargetBehindWalls;

    public SensorRange(final double range) {
        this.range = range;
        this.seen = TargetingConditions.forNonCombat().range(range);
        this.attackTarget = this.seen.copy().ignoreInvisibilityTesting();
        this.attackable = TargetingConditions.forCombat().range(range);
        this.attackableTarget = this.attackable.copy().ignoreInvisibilityTesting();
        this.attackableBehindWalls = this.attackable.copy().ignoreLineOfSight();
        this.attackableTargetBehindWalls = this.attackableBehindWalls.copy().ignoreInvisibilityTesting();
    }
}
