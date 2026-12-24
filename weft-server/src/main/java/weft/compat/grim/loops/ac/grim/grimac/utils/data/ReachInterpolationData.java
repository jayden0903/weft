package weft.compat.grim.loops.ac.grim.grimac.utils.data;

import weft.compat.ClassTemplate.Add;
import weft.compat.grim.loops.ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;

/** One step of the way of an entity: from an area it may be in to an area it will be in. */
public class ReachInterpolationData {

    private SimpleCollisionBox targetLocation;
    public SimpleCollisionBox startingLocation;
    private int interpolationStepsLowBound;
    private int interpolationStepsHighBound;
    private int interpolationSteps;

    @Add
    public SimpleCollisionBox weft$target() {
        return this.targetLocation;
    }

    /** Whether every further step leaves this as it is: it is at the target, and cannot be anywhere else. */
    @Add
    public boolean weft$rests() {
        return this.interpolationStepsLowBound == this.interpolationSteps && this.interpolationStepsHighBound == this.interpolationSteps;
    }
}
