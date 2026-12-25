package weft.compat.grim.loops.ac.grim.grimac.utils.data.packetentity;

import weft.compat.grim.loops.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.entity.type.EntityType;

public abstract class TypedPacketEntity {

    public final boolean isBoat = Boolean.parseBoolean(null);
    public final boolean isHappyGhast = Boolean.parseBoolean(null);

    public native EntityType getType();
}
