package weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event;

import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.wrapper.PacketWrapper;

public abstract class ProtocolPacketEvent {

    public native Object getChannel();

    public native PacketWrapper<?> getLastUsedWrapper();

    public native void setLastUsedWrapper(PacketWrapper<?> lastUsedWrapper);
}
