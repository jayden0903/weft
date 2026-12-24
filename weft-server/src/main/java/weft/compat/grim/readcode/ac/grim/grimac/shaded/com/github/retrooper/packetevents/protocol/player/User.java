package weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.player;

import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.resources.ResourceLocation;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.util.mappings.IRegistry;

public class User {

    public native int getEntityId();

    public native IRegistry<?> getRegistry(ResourceLocation registryKey, ClientVersion version);
}
