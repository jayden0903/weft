package weft.net;

import io.papermc.paper.configuration.GlobalConfigTestingBase;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.network.Connection;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LeaveQueueTest {

    /** The server stops, or its plugins are loaded again, while players wait: their listeners have to hear of each of them before that. */
    @Test
    void whoWaitsLeavesBeforeThePluginsAreSwitchedOff() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        GlobalConfigTestingBase.setupGlobalConfigForTest(net.minecraft.core.RegistryAccess.EMPTY);
        final List<Integer> gone = new ArrayList<>();
        final List<Connection> connections = Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < 5; ++i) {
            final int number = i;
            final Connection connection = Mockito.mock(Connection.class);
            Mockito.when(connection.getPacketListener()).thenReturn(Mockito.mock(ServerGamePacketListenerImpl.class));
            Mockito.doAnswer(call -> {
                gone.add(number);
                Thread.sleep(number == 0 ? 30L : 0L); // the time of this tick is used up
                Mockito.when(connection.weft$hasLeft()).thenReturn(true);
                if (number == 2) {
                    throw new IllegalStateException("of a listener");
                }
                return null;
            }).when(connection).handleDisconnection();
            connections.add(connection);
        }
        assertFalse(LeaveQueue.hasToWait(connections.get(0)));
        LeaveQueue.leave(connections.get(0));
        for (final Connection connection : connections.subList(1, 5)) {
            assertTrue(LeaveQueue.hasToWait(connection));
        }
        assertEquals(List.of(0), gone);
        LeaveQueue.finish(connections);
        assertEquals(List.of(0, 1, 2, 3, 4), gone);
        for (final Connection connection : connections) {
            assertFalse(connection.weft$waitsToLeave);
        }
        LeaveQueue.finish(connections);
        assertEquals(5, gone.size());
    }
}
