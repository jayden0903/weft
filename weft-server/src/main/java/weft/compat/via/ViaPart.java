package weft.compat.via;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import weft.Switch;
import weft.compat.ClassTemplate;
import weft.compat.PatchedPlugin;
import weft.net.PacketWatcher;

/**
 * For a client that needs no translation the encoder of ViaVersion counts a packet and hands it on. It says so beforehand
 * ({@link PacketWatcher}), so that packets can go past it when the others in the pipeline do nothing with them either, see
 * {@link weft.net.Pass}. The count is still right, and packets for all other clients go through ViaVersion as ever.
 */
public final class ViaPart implements PatchedPlugin {

    public static final Switch SWITCH = Switch.of("via.pass", true);

    static final String VERSION = "5.13.2";
    static final String CODE = "weft/compat/via/code/";
    private static final String VIA = "com/viaversion/viaversion/";
    static final String ENCODER = VIA + "bukkit/handlers/BukkitEncodeHandler";

    /** Every class that is changed or relied on, see {@link weft.compat.ClassSum}. */
    private static final String SUMS = """
        91672eb1dddc9f68 api/connection/UserConnection
        1d4869a7b5a66175 api/protocol/packet/PacketTracker
        eedffe71b983d098 bukkit/handlers/BukkitChannelInitializer
        a2fa0b9dbdb7a036 bukkit/handlers/BukkitEncodeHandler
        a4fea6b65693b568 connection/UserConnectionImpl
        4272abd26def5385 platform/ViaEncodeHandler
        """;

    @Override
    public String plugin() {
        return "ViaVersion";
    }

    @Override
    public boolean on() {
        return SWITCH.enabled();
    }

    @Override
    public Map<String, String> table(final String version) {
        if (!version.equals(VERSION)) {
            return null;
        }
        final Map<String, String> out = new LinkedHashMap<>();
        for (final String line : SUMS.split("\n")) {
            final int space = line.indexOf(' ');
            out.put(VIA + line.substring(space + 1), line.substring(0, space));
        }
        return out;
    }

    @Override
    public Map<String, byte[]> patch(final String version, final Map<String, byte[]> classes) throws IOException {
        final ClassNode node = new ClassNode();
        try (final InputStream in = ViaPart.class.getResourceAsStream('/' + CODE + ENCODER + ".class")) {
            new ClassReader(ClassTemplate.apply(classes.get(ENCODER + ".class"), in.readAllBytes(), CODE, Map.of())).accept(node, 0);
        }
        node.interfaces.add(Type.getInternalName(PacketWatcher.class));
        final ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return Map.of(ENCODER + ".class", writer.toByteArray());
    }

    @Override
    public String items(final String version) {
        return "packets that need no translation go past it. Off: -Dweft.via.pass=false";
    }
}
