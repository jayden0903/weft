package weft.compat.grim.loops.ac.grim.grimac.utils.data.interpolation;

import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.compat.grim.Crowd;
import weft.compat.grim.Loops;
import weft.compat.grim.loops.ac.grim.grimac.player.GrimPlayer;
import weft.compat.grim.loops.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.vector.positionpath.PositionPath;
import weft.compat.grim.loops.ac.grim.grimac.shaded.com.github.retrooper.packetevents.util.Vector3d;
import weft.compat.grim.loops.ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import weft.compat.grim.loops.ac.grim.grimac.utils.data.ReachInterpolationData;
import weft.compat.grim.loops.ac.grim.grimac.utils.data.packetentity.PacketEntity;

/**
 * Keeps an area that the entity cannot have left, see {@link weft.compat.grim.Loops}. All places come from the start and the target of the
 * last two steps. Ticks move it between these, and a new step starts where the entity may be now, so only a new target can lie outside.
 */
public final class LegacyEntityInterpolation implements EntityInterpolation {

    private GrimPlayer player;
    private PacketEntity entity;
    private ReachInterpolationData oldPacketLocation;
    private ReachInterpolationData newPacketLocation;

    @Add
    private double weft$minX;
    @Add
    private double weft$maxX;
    @Add
    private double weft$minZ;
    @Add
    private double weft$maxZ;
    /** How far the entity reaches out of the area at most. 0: nothing is known about the area. */
    @Add
    private double weft$reach;
    /** Only the last step is left, and it has arrived. */
    @Add
    private boolean weft$rests;

    private native void weft$begin(PositionPath path, boolean relative, boolean hasPos, double x, double y, double z, Float xRot, Float yRot, boolean positionSync, int transaction);

    private native void weft$reset(SimpleCollisionBox box);

    private native void weft$tick(boolean tickingReliably);

    private native void weft$confirm(int transaction);

    private native SimpleCollisionBox weft$position();

    private native SimpleCollisionBox weft$hitbox(GrimPlayer player, PacketEntity entity);

    public LegacyEntityInterpolation(final GrimPlayer player, final PacketEntity entity, final SimpleCollisionBox position) {
    }

    /** That of the player who sees this entity. Null: it takes its steps as it is told. */
    @Add
    private Crowd weft$crowd;
    /** How many steps of the crowd it has taken. */
    @Add
    private int weft$steps;
    /** Verify mode: the same way, with every step in time. */
    @Add
    private LegacyEntityInterpolation weft$inTime;

    @Add
    public void weft$join(final Crowd crowd) {
        this.weft$crowd = crowd;
        this.weft$steps = crowd.steps();
        this.weft$tellArea();
        if (Weft.VERIFY && this.weft$inTime == null) {
            this.weft$inTime = new LegacyEntityInterpolation(this.player, this.entity, this.weft$position());
        }
    }

    @Add
    public void weft$part() {
        this.weft$catchUp();
        this.weft$crowd = null;
    }

    @Add
    public void weft$leaveOut(final Crowd crowd) {
        this.weft$catchUp();
        this.weft$steps = crowd.steps() + 1;
    }

    /** Takes the steps that it has missed. Has to come before everything that asks for the place or changes the way. */
    @Add
    private void weft$catchUp() {
        final Crowd crowd = this.weft$crowd;
        if (crowd == null) {
            return;
        }
        final int missed = crowd.steps() - this.weft$steps;
        if (missed == 0) {
            return;
        }
        this.weft$steps = crowd.steps();
        for (int ago = missed, last = Math.max(0, missed - Crowd.KEPT); ago > last && !this.weft$rests; --ago) {
            this.weft$tick(crowd.wasReliable(ago));
            this.weft$rests = this.oldPacketLocation == null && this.newPacketLocation.weft$rests();
        }
    }

    @Add
    private void weft$tellArea() {
        final Crowd crowd = this.weft$crowd;
        if (crowd != null) {
            final double reach = this.weft$reach;
            if (reach > 0.0) {
                crowd.setArea(this.entity.weft$place(), this.weft$minX - reach, this.weft$maxX + reach, this.weft$minZ - reach, this.weft$maxZ + reach);
            } else {
                crowd.setAnywhere(this.entity.weft$place());
            }
        }
    }

    @Add
    public void weft$verifyStep(final boolean reliable, final boolean compare) {
        this.weft$inTime.weft$tick(reliable);
        if (compare) {
            this.position();
        }
    }

    @Add
    private SimpleCollisionBox weft$compared(final SimpleCollisionBox own, final SimpleCollisionBox inTime) {
        Loops.checkSteps(own.minX == inTime.minX && own.minY == inTime.minY && own.minZ == inTime.minZ && own.maxX == inTime.maxX && own.maxY == inTime.maxY && own.maxZ == inTime.maxZ, this.entity);
        return own;
    }

    @Replace
    public void confirm(final int transaction) {
        this.weft$catchUp();
        this.weft$confirm(transaction);
        if (this.weft$inTime != null) {
            this.weft$inTime.weft$confirm(transaction);
        }
    }

    @Replace
    public SimpleCollisionBox position() {
        this.weft$catchUp();
        final SimpleCollisionBox box = this.weft$position();
        return this.weft$inTime == null ? box : this.weft$compared(box, this.weft$inTime.weft$position());
    }

    @Replace
    public SimpleCollisionBox hitbox(final GrimPlayer player, final PacketEntity entity) {
        this.weft$catchUp();
        final SimpleCollisionBox box = this.weft$hitbox(player, entity);
        return this.weft$inTime == null ? box : this.weft$compared(box, this.weft$inTime.weft$hitbox(player, entity));
    }

    @Replace
    public void begin(final PositionPath path, final boolean relative, final boolean hasPos, final double x, final double y, final double z,
                      final Float xRot, final Float yRot, final boolean positionSync, final int transaction) {
        this.weft$catchUp();
        if (this.weft$inTime != null) {
            this.weft$inTime.weft$begin(path, relative, hasPos, x, y, z, xRot, yRot, positionSync, transaction);
        }
        final double reach = this.weft$reach;
        this.weft$reach = 0.0;
        this.weft$rests = false;
        this.weft$begin(path, relative, hasPos, x, y, z, xRot, yRot, positionSync, transaction);
        if (reach > 0.0) {
            this.weft$reach = reach;
            final Vector3d target = this.entity.trackedServerPosition.getPos();
            this.weft$include(target.x, target.x, target.z, target.z);
        }
        this.weft$tellArea();
    }

    @Replace
    public void reset(final SimpleCollisionBox box) {
        this.weft$catchUp();
        this.weft$reach = 0.0;
        this.weft$rests = false;
        this.weft$reset(box);
        this.weft$tellArea();
        if (this.weft$inTime != null) {
            this.weft$inTime.weft$reset(box);
        }
    }

    @Replace
    public void tick(final boolean tickingReliably) {
        if (this.weft$crowd != null) {
            this.weft$catchUp(); // has counted this one already
            return;
        }
        if (this.weft$rests && Loops.BOXES.on()) {
            if (Weft.VERIFY) {
                this.weft$tick(tickingReliably);
                Loops.checkRest(this.oldPacketLocation == null && this.newPacketLocation.weft$rests(), this.entity);
            }
            return;
        }
        this.weft$tick(tickingReliably);
        this.weft$rests = this.oldPacketLocation == null && this.newPacketLocation.weft$rests();
    }

    /** See {@link PacketEntity#weft$ahead}. */
    @Add
    public int weft$ahead(final boolean moves) {
        final ReachInterpolationData step = this.newPacketLocation;
        return step == null ? 0 : (int) this.weft$reach + step.weft$ahead(moves);
    }

    /** Whether the entity cannot touch this box, whatever else is asked of it. */
    @Add
    public boolean weft$isFar(final SimpleCollisionBox box) {
        final double x = Math.max(box.minX - this.weft$maxX, this.weft$minX - box.maxX);
        final double z = Math.max(box.minZ - this.weft$maxZ, this.weft$minZ - box.maxZ);
        return this.weft$reach > 0.0 && Math.max(x, z) > this.weft$reach;
    }

    /** The size may be another one from now on. */
    @Add
    public void weft$forget() {
        this.weft$reach = 0.0;
        this.weft$tellArea();
    }

    /** Makes the area as small as it can be. */
    @Add
    public void weft$measure(final double reach) {
        this.weft$reach = reach;
        if (reach > 0.0) {
            this.weft$minX = this.weft$minZ = Double.POSITIVE_INFINITY;
            this.weft$maxX = this.weft$maxZ = Double.NEGATIVE_INFINITY;
            this.weft$include(this.newPacketLocation);
            if (this.oldPacketLocation != null) {
                this.weft$include(this.oldPacketLocation);
            }
        }
        this.weft$tellArea();
    }

    @Add
    private void weft$include(final ReachInterpolationData step) {
        final SimpleCollisionBox start = step.startingLocation;
        this.weft$include(start.minX, start.maxX, start.minZ, start.maxZ);
        final SimpleCollisionBox target = step.weft$target();
        this.weft$include(target.minX, target.maxX, target.minZ, target.maxZ);
    }

    @Add
    private void weft$include(final double minX, final double maxX, final double minZ, final double maxZ) {
        // either may be the smaller one
        final double x0 = Math.min(minX, maxX);
        final double x1 = Math.max(minX, maxX);
        final double z0 = Math.min(minZ, maxZ);
        final double z1 = Math.max(minZ, maxZ);
        if (x0 > -Loops.LIMIT && x1 < Loops.LIMIT && z0 > -Loops.LIMIT && z1 < Loops.LIMIT) {
            this.weft$minX = Math.min(this.weft$minX, x0);
            this.weft$maxX = Math.max(this.weft$maxX, x1);
            this.weft$minZ = Math.min(this.weft$minZ, z0);
            this.weft$maxZ = Math.max(this.weft$maxZ, z1);
        } else {
            this.weft$reach = 0.0; // also for what is not a number
        }
    }
}
