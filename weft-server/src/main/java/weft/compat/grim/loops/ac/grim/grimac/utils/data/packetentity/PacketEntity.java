package weft.compat.grim.loops.ac.grim.grimac.utils.data.packetentity;

import java.util.Optional;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.compat.grim.Loops;
import weft.compat.grim.loops.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.attribute.Attribute;
import weft.compat.grim.loops.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.attribute.Attributes;
import weft.compat.grim.loops.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import weft.compat.grim.loops.ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import weft.compat.grim.loops.ac.grim.grimac.utils.data.TrackedPosition;
import weft.compat.grim.loops.ac.grim.grimac.utils.data.attribute.ValuedAttribute;
import weft.compat.grim.loops.ac.grim.grimac.utils.data.interpolation.EntityInterpolation;
import weft.compat.grim.loops.ac.grim.grimac.utils.data.interpolation.LegacyEntityInterpolation;

public class PacketEntity extends TypedPacketEntity {

    public TrackedPosition trackedServerPosition;
    private EntityInterpolation interpolation;

    /** Touches nothing, as no comparison with it is true. */
    @Add
    private static final SimpleCollisionBox weft$nowhere = new SimpleCollisionBox(Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, false);

    public native SimpleCollisionBox getPossibleCollisionBoxes();

    public native double getAttributeValue(Attribute attribute);

    private native Optional<ValuedAttribute> weft$getAttribute(Attribute attribute);

    private native void weft$setAttribute(Attribute attribute, double value);

    private native void weft$resetAttributes();

    /** The box of this entity, or one that touches nothing if this one does not touch the player's. Only for whoever asks nothing else of it. */
    @Add
    public SimpleCollisionBox weft$boxNear(final SimpleCollisionBox player) {
        if (!Loops.BOXES.on() || !(this.interpolation instanceof final LegacyEntityInterpolation way)) {
            return this.getPossibleCollisionBoxes();
        }
        if (way.weft$isFar(player)) {
            if (Weft.VERIFY) {
                Loops.checkFar(player.isCollided(this.getPossibleCollisionBoxes()), this);
            }
            return weft$nowhere;
        }
        final SimpleCollisionBox box = this.getPossibleCollisionBoxes();
        way.weft$measure(this.weft$reach());
        return box;
    }

    @Add
    private double weft$reach() {
        if (this instanceof PacketEntitySelf || this instanceof PacketEntitySizeable) {
            return 0.0; // has a box of its own, or a size that changes without notice
        }
        return Loops.reach(this.getType() == EntityTypes.ENDER_DRAGON, this.getAttributeValue(Attributes.SCALE));
    }

    // whoever gets the scale may change it

    @Add
    private void weft$forget() {
        if (this.interpolation instanceof final LegacyEntityInterpolation way) {
            way.weft$forget();
        }
    }

    @Replace
    public Optional<ValuedAttribute> getAttribute(final Attribute attribute) {
        if (attribute == Attributes.SCALE) {
            this.weft$forget();
        }
        return this.weft$getAttribute(attribute);
    }

    @Replace
    public void setAttribute(final Attribute attribute, final double value) {
        if (attribute == Attributes.SCALE) {
            this.weft$forget();
        }
        this.weft$setAttribute(attribute, value);
    }

    @Replace
    public void resetAttributes() {
        this.weft$forget();
        this.weft$resetAttributes();
    }
}
