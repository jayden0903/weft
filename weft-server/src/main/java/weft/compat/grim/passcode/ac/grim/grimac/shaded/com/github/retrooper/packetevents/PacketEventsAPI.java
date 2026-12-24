package weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents;

import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event.EventManager;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.manager.server.ServerManager;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.settings.PacketEventsSettings;

public abstract class PacketEventsAPI<T> {

    public native EventManager getEventManager();

    public native PacketEventsSettings getSettings();

    public abstract ServerManager getServerManager();
}
