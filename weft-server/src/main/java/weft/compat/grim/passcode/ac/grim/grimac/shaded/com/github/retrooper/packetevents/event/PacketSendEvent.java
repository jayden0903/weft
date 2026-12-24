package weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event;

public class PacketSendEvent extends ProtocolPacketEvent {

    public native void call(PacketListenerCommon listener);

    public native boolean hasTasksAfterSend();
}
