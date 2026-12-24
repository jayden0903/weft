package weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.wrapper.play.server;

import io.netty.buffer.Unpooled;
import java.util.List;
import weft.compat.ClassTemplate.Add;
import weft.compat.grim.LateList;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.manager.server.ServerVersion;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.player.ClientVersion;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.player.Equipment;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.player.User;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.wrapper.PacketWrapper;

public class WrapperPlayServerEntityEquipment extends PacketWrapper<WrapperPlayServerEntityEquipment> {

    private int entityId;
    private List<Equipment> equipment;

    public WrapperPlayServerEntityEquipment(final int entityId, final List<Equipment> equipment) {
    }

    protected native void readEquipment();

    public native int getEntityId();

    public native List<Equipment> getEquipment();

    /** These bytes can be read, they were before. They are when somebody asks what they say. */
    @Add
    public void weft$readLater(final int entityId, final byte[] equipment) {
        final User user = this.user;
        final ServerVersion serverVersion = this.serverVersion;
        final ClientVersion clientVersion = this.clientVersion;
        this.entityId = entityId;
        this.equipment = new LateList<>(() -> weft$read(equipment, user, serverVersion, clientVersion));
    }

    @Add
    public static List<Equipment> weft$read(final byte[] equipment, final User user, final ServerVersion serverVersion, final ClientVersion clientVersion) {
        final WrapperPlayServerEntityEquipment reader = new WrapperPlayServerEntityEquipment(0, null);
        reader.user = user;
        reader.serverVersion = serverVersion;
        reader.clientVersion = clientVersion;
        reader.buffer = Unpooled.wrappedBuffer(equipment);
        reader.readEquipment();
        return reader.equipment;
    }
}
