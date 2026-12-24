package weft.compat.via;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.embedded.EmbeddedChannel;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import weft.compat.ClassSum;
import weft.net.PacketWatcher;

/** The changed encoder against that of the release: {@code -Dweft.via.jar=<ViaVersion 5.13.2>}, skipped without. */
@Tag("Normal")
class ViaPartTest {

    private static final String VIA = "com.viaversion.viaversion.";

    @Test
    void saysWhatItDoes() throws Exception {
        final String name = System.getProperty("weft.via.jar");
        assumeTrue(name != null && Files.exists(Path.of(name)), "no jar of ViaVersion");
        final ViaPart part = new ViaPart();
        assertNull(part.table("5.13.1"));
        final Map<String, String> table = part.table(ViaPart.VERSION);
        final Map<String, byte[]> classes = new HashMap<>();
        try (JarFile jar = new JarFile(name)) {
            for (final Map.Entry<String, String> entry : table.entrySet()) {
                final byte[] bytes = jar.getInputStream(jar.getEntry(entry.getKey() + ".class")).readAllBytes();
                assertEquals(entry.getValue(), ClassSum.of(bytes), entry.getKey());
                classes.put(entry.getKey() + ".class", bytes);
            }
        }
        final Map<String, byte[]> patched = part.patch(ViaPart.VERSION, classes);
        final ClassLoader loader = new URLClassLoader(new URL[] {Path.of(name).toUri().toURL()}, ViaPartTest.class.getClassLoader()) {
            @Override
            protected Class<?> findClass(final String name) throws ClassNotFoundException {
                final byte[] bytes = patched.get(name.replace('.', '/') + ".class");
                return bytes == null ? super.findClass(name) : this.defineClass(name, bytes, 0, bytes.length);
            }
        };
        final Class<?> manager = loader.loadClass(VIA + "api.ViaManager"); // connections are entered there
        loader.loadClass(VIA + "api.Via").getMethod("init", manager).invoke(null, mock(manager, RETURNS_DEEP_STUBS));
        final Class<?> connections = loader.loadClass(VIA + "connection.UserConnectionImpl");
        final Object connection = connections.getConstructor(Channel.class).newInstance(new EmbeddedChannel());
        final ChannelHandler encoder = (ChannelHandler) loader.loadClass(VIA + "bukkit.handlers.BukkitEncodeHandler")
            .getConstructor(loader.loadClass(VIA + "api.connection.UserConnection")).newInstance(connection);
        assertTrue(List.of(encoder.getClass().getInterfaces()).contains(PacketWatcher.class));
        final PacketWatcher watcher = (PacketWatcher) encoder;
        connections.getMethod("setActive", boolean.class).invoke(connection, false); // as for a client of the server's version
        assertEquals(PacketWatcher.IGNORES, watcher.weft$look(1));
        watcher.weft$missed();
        assertEquals(1L, sent(connection));

        final EmbeddedChannel channel = new EmbeddedChannel(encoder); // what it does itself
        final ByteBuf packet = Unpooled.wrappedBuffer(new byte[] {1, 2, 3});
        assertTrue(channel.writeOutbound(packet));
        assertSame(packet, channel.readOutbound());
        assertEquals(2L, sent(connection));

        connections.getMethod("setActive", boolean.class).invoke(connection, true);
        assertEquals(PacketWatcher.ACTS, watcher.weft$look(1));
    }

    private static long sent(final Object connection) throws Exception {
        final Object tracker = connection.getClass().getMethod("getPacketTracker").invoke(connection);
        return (long) tracker.getClass().getMethod("getSentPackets").invoke(tracker);
    }
}
