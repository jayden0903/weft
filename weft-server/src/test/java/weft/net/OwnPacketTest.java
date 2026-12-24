package weft.net;

import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import weft.compat.protocollib.Injections;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Of a packet that the server makes for each player, one object goes to all of them only if no plugin writes into it. */
class OwnPacketTest {

    @Test
    void whatProtocolLibShowsToAListenerIsNotShared() {
        final Injections listened = mock(Injections.class), nobodyListens = mock(Injections.class);
        when(nobodyListens.ignores(ArgumentMatchers.<Packet<?>>any())).thenReturn(true);
        final Packet<?> packet = new ClientboundRemoveEntitiesPacket(3);
        assertFalse(Tape.mayStandForAll(listened, packet));
        assertTrue(Tape.mayStandForAll(nobodyListens, packet));
        assertTrue(Tape.mayStandForAll((Injections) null, packet));
    }
}
