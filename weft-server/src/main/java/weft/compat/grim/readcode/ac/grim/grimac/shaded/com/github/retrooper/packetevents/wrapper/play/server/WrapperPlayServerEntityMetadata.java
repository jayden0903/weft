package weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.wrapper.play.server;

import java.util.List;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.wrapper.PacketWrapper;

public class WrapperPlayServerEntityMetadata extends PacketWrapper<WrapperPlayServerEntityMetadata> {

    public WrapperPlayServerEntityMetadata(final int entityID, final List<EntityData<?>> entityMetadata) {
    }

    public native int getEntityId();

    public native List<EntityData<?>> getEntityMetadata();
}
