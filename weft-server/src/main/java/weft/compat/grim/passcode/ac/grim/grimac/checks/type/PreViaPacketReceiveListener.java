package weft.compat.grim.passcode.ac.grim.grimac.checks.type;

import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event.PacketReceiveEvent;

public interface PreViaPacketReceiveListener {

    void onPreViaPacketReceive(PacketReceiveEvent event);
}
