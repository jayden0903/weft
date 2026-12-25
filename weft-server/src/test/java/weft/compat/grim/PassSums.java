package weft.compat.grim;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassReader;
import weft.compat.ClassSum;

/** Which classes of a release {@link PassPart} and {@link weft.compat.via.ViaPart} rely on, and their sums. Prints the tables for both: PassSums GrimAC.jar ViaVersion.jar */
final class PassSums {

    static final String GRIM = "ac/grim/grimac/";
    static final String VIA = "com/viaversion/viaversion/";
    private static final String EVENTS = "shaded/com/github/retrooper/packetevents/";
    private static final String HANDLERS = "shaded/io/github/retrooper/packetevents/";

    /** Besides the listeners and checks: everything that decides who is called with what, and what the replaced methods ask. */
    private static final List<String> GRIM_RELIED = List.of(
        EVENTS + "PacketEvents", EVENTS + "PacketEventsAPI", EVENTS + "settings/PacketEventsSettings",
        EVENTS + "event/PacketEvent", EVENTS + "event/ProtocolPacketEvent", EVENTS + "event/PacketSendEvent", EVENTS + "event/simple/PacketPlaySendEvent",
        EVENTS + "event/PacketListenerCommon", EVENTS + "event/PacketListenerAbstract",
        EVENTS + "util/PacketEventsImplHelper", EVENTS + "util/EventCreationUtil",
        EVENTS + "protocol/ConnectionState", EVENTS + "protocol/PacketSide", EVENTS + "protocol/player/User", EVENTS + "protocol/player/ClientVersion", EVENTS + "manager/server/ServerVersion",
        EVENTS + "protocol/packettype/PacketType", EVENTS + "protocol/packettype/PacketType$Play", EVENTS + "protocol/packettype/PacketType$Play$Server",
        EVENTS + "wrapper/PacketWrapper", EVENTS + "wrapper/play/server/WrapperPlayServerEntityVelocity", EVENTS + "wrapper/play/server/WrapperPlayServerEntityAnimation",
        EVENTS + "wrapper/play/server/WrapperPlayServerEntityMetadata",
        HANDLERS + "util/viaversion/ViaVersionUtil", HANDLERS + "injector/connection/ServerConnectionInitializer",
        "GrimAPI", "utils/anticheat/PlayerDataManager", "player/GrimPlayer", "utils/latency/CompensatedEntities", "manager/init/start/PacketManager", "checks/type/PacketSendListener",
        "utils/data/TrackerData", "utils/data/interpolation/EntityMovementTransaction", "utils/latency/LatencyUtils", EVENTS + "util/LogManager",
        EVENTS + "wrapper/play/server/WrapperPlayServerEntityRelativeMove", EVENTS + "wrapper/play/server/WrapperPlayServerEntityRelativeMoveAndRotation",
        EVENTS + "wrapper/play/server/WrapperPlayServerEntityRotation", EVENTS + "wrapper/play/server/WrapperPlayServerEntityPositionSync",
        EVENTS + "protocol/entity/EntityPositionData",
        "checks/type/PreViaPacketSendListener", "checks/type/PacketReceiveListener", "checks/type/PreViaPacketReceiveListener",
        EVENTS + "event/PacketReceiveEvent", EVENTS + "event/simple/PacketPlayReceiveEvent", EVENTS + "protocol/packettype/PacketType$Play$Client",
        EVENTS + "wrapper/play/client/WrapperPlayClientPlayerFlying");

    private static final List<String> VIA_RELIED = List.of("bukkit/handlers/BukkitEncodeHandler", "platform/ViaEncodeHandler", "connection/UserConnectionImpl", "api/connection/UserConnection",
        "api/protocol/packet/PacketTracker", "bukkit/handlers/BukkitChannelInitializer");

    private PassSums() {
    }

    static String grim(final JarFile jar) throws IOException {
        final TreeSet<String> names = new TreeSet<>();
        GRIM_RELIED.forEach(name -> names.add(GRIM + name));
        names.addAll(PassPart.CHANGED);
        for (final Map<String, ?> table : Listeners.tables()) {
            table.keySet().forEach(name -> names.add(name.replace('.', '/')));
        }
        for (final Map<String, ?> table : Receivers.tables()) {
            table.keySet().forEach(name -> names.add(name.replace('.', '/')));
        }
        for (final String name : List.copyOf(names)) { // what they inherit
            for (String above = name; above.startsWith(GRIM); above = new ClassReader(read(jar, above)).getSuperName()) {
                names.add(above);
            }
        }
        return sums(jar, names, GRIM);
    }

    static String via(final JarFile jar) throws IOException {
        return sums(jar, VIA_RELIED.stream().map(VIA::concat).sorted().toList(), VIA);
    }

    private static String sums(final JarFile jar, final Collection<String> names, final String prefix) throws IOException {
        final StringBuilder out = new StringBuilder();
        for (final String name : names) {
            out.append(ClassSum.of(read(jar, name))).append(' ').append(name.substring(prefix.length())).append('\n');
        }
        return out.toString();
    }

    static byte[] read(final JarFile jar, final String name) throws IOException {
        final JarEntry entry = jar.getJarEntry(name + ".class");
        if (entry == null) {
            throw new IllegalStateException("not in " + jar.getName() + ": " + name);
        }
        return jar.getInputStream(entry).readAllBytes();
    }

    public static void main(final String[] args) throws IOException {
        try (JarFile grim = new JarFile(args[0]); JarFile via = new JarFile(args[1])) {
            System.out.println(grim(grim).indent(8) + "\n" + via(via).indent(8));
        }
    }
}
