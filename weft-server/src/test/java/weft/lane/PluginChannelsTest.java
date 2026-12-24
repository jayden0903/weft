package weft.lane;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import weft.compat.protocollib.Door;
import weft.entity.Unsafely;
import weft.net.RandomItems;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/** Packets that areas have put down for the server thread, because a plugin has made the channel. */
class PluginChannelsTest {

    @BeforeAll
    static void start() throws Exception {
        RandomItems.registries(); // with the settings of Paper; without registries they would spoil a class that later tests need
    }

    private static Field field(final Class<?> owner, final String name) throws ReflectiveOperationException {
        final Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Connection connection(final List<String> sent, final String name, final Throwable thrown) throws ReflectiveOperationException {
        final Connection connection = mock(Connection.class);
        Unsafely.set(Connection.class, "weft$door", connection, new Door());
        doAnswer(call -> {
            sent.add(name);
            if (thrown != null) {
                throw thrown;
            }
            return null;
        }).when(connection).weft$sendKept(any(), any(), anyBoolean(), anyInt());
        return connection;
    }

    /** A plugin that was made for another version throws an error, not an exception. */
    @Test
    @SuppressWarnings("unchecked")
    void errorOfOneChannelLeavesTheOthersTheirPackets() throws ReflectiveOperationException, InterruptedException {
        final List<String> sent = new ArrayList<>();
        final Constructor<?> constructor = Class.forName("weft.lane.PluginChannels$Sent").getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        final Queue<Object> queue = (Queue<Object>)field(PluginChannels.class, "QUEUE").get(null);
        queue.add(constructor.newInstance(connection(sent, "exception", new IllegalStateException("test")), null, null, true, 0));
        queue.add(constructor.newInstance(connection(sent, "error", new AbstractMethodError("test")), null, null, true, 0));
        queue.add(constructor.newInstance(connection(sent, "good", null), null, null, true, 0));
        final Throwable[] thrown = {null};
        final Thread main = new TickThread(() -> {
            try {
                final Field server = field(MinecraftServer.class, "SERVER");
                final Object before = server.get(null);
                server.set(null, mock(MinecraftServer.class));
                try {
                    PluginChannels.sendAll();
                } finally {
                    server.set(null, before);
                }
            } catch (final Throwable t) {
                thrown[0] = t;
            }
        }, "test main");
        main.start();
        main.join();
        queue.clear();
        assertNull(thrown[0], () -> String.valueOf(thrown[0]));
        assertEquals(List.of("exception", "error", "good"), sent);
    }
}
