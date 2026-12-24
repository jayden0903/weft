package weft.compat.via.code.com.viaversion.viaversion.bukkit.handlers;

import weft.compat.ClassTemplate.Add;
import weft.compat.via.ViaPart;
import weft.compat.via.code.com.viaversion.viaversion.connection.UserConnectionImpl;
import weft.compat.via.code.com.viaversion.viaversion.platform.ViaEncodeHandler;
import weft.net.PacketWatcher;

public final class BukkitEncodeHandler extends ViaEncodeHandler implements PacketWatcher {

    /** For a client of the server's own version ViaVersion counts the packet and hands it on. */
    @Add
    public int weft$look(final int packet) {
        return ViaPart.SWITCH.on() && this.connection.getClass() == (Class<?>) UserConnectionImpl.class && !this.connection.shouldTransformPacket() ? IGNORES : ACTS;
    }

    @Add
    public boolean weft$isHis(final int entity) {
        return false; // not asked
    }

    @Add
    public void weft$missed() {
        this.connection.checkClientboundPacket();
    }
}
