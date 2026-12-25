package weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event;

import java.util.List;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.ConnectionState;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.player.User;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.wrapper.PacketWrapper;

public abstract class ProtocolPacketEvent extends PacketEvent {

    public native PacketTypeCommon getPacketType();

    public native ConnectionState getConnectionState();

    public native User getUser();

    public native Object getByteBuf();

    public native boolean isCancelled();

    public native boolean needsReEncode();

    public native PacketWrapper<?> getLastUsedWrapper();

    public native boolean hasPostTasks();
}
