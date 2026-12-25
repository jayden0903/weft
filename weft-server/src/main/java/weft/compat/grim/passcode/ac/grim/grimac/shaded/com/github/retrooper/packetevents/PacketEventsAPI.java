package weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents;

import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event.EventManager;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.manager.server.ServerManager;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.settings.PacketEventsSettings;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.util.LogManager;

public abstract class PacketEventsAPI<T> {

    public native EventManager getEventManager();

    public native PacketEventsSettings getSettings();

    public native LogManager getLogManager();

    public abstract ServerManager getServerManager();
}
