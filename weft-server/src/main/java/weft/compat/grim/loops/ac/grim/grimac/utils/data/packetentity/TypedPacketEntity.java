package weft.compat.grim.loops.ac.grim.grimac.utils.data.packetentity;

import weft.compat.grim.loops.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.entity.type.EntityType;

public abstract class TypedPacketEntity {

    public native EntityType getType();
}
