package weft.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.Connection;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import weft.compat.protocollib.Injections;

/** Packets of which the server makes one for every player: a plugin may write into the one of a player, and sees in it what the server has written. */
class OwnPacketTest {

    @BeforeAll
    static void start() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        TapeConnectionTest.configure();
    }

    @Test
    void whatProtocolLibShowsToAListenerIsNotShared() {
        final Injections listened = mock(Injections.class), nobodyListens = mock(Injections.class);
        when(nobodyListens.ignores(any(Packet.class))).thenReturn(true);
        for (final Packet<?> packet : new Packet<?>[] {new ClientboundBlockDestructionPacket(3, new BlockPos(1, 2, 3), 4), new ClientboundRemoveEntitiesPacket(3)}) {
            assertFalse(Tape.mayStandForAll(listened, packet));
            assertTrue(Tape.mayStandForAll(nobodyListens, packet));
            assertTrue(Tape.mayStandForAll((Injections) null, packet));
        }
    }

    /** The bytes know no progress below 0, so an object that is read from them would say 255. */
    @Test
    void cracksThatGoAwayKeepTheirProgress() {
        final Connection connection = new Connection(PacketFlow.SERVERBOUND);
        connection.weft$playProtocol = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(RegistryAccess.EMPTY));
        for (int progress = -1; progress <= 10; ++progress) {
            final ClientboundBlockDestructionPacket packet = new ClientboundBlockDestructionPacket(77, new BlockPos(-5, 64, 9), progress);
            final ClientboundBlockDestructionPacket own = (ClientboundBlockDestructionPacket) new SharedPacket(packet, true).object(connection);
            assertNotSame(packet, own);
            assertNotSame(own, new SharedPacket(packet, true).object(connection));
            assertEquals(progress, own.getProgress());
            assertEquals(packet.getId(), own.getId());
            assertEquals(packet.getPos(), own.getPos());
            assertSame(packet, new SharedPacket(packet).object(connection)); // Paper sends one object to all
        }
    }
}
