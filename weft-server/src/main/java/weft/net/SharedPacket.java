package weft.net;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.Channel;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundMoveMinecartPacket;
import net.minecraft.network.protocol.game.ClientboundProjectilePowerPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityLinkPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket;
import net.minecraft.network.syncher.EntityDataSerializer;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import weft.Verify;

/** A packet that several players get, encoded by the event loop that needs it first. */
final class SharedPacket {

    /** Packets whose bytes depend on nothing but their own content. Text and items may differ from player to player. */
    private static final Set<Class<?>> TYPES = new ReferenceOpenHashSet<>(List.of(
        ClientboundMoveEntityPacket.Pos.class, ClientboundMoveEntityPacket.Rot.class, ClientboundMoveEntityPacket.PosRot.class,
        ClientboundRotateHeadPacket.class, ClientboundEntityPositionSyncPacket.class, ClientboundSetEntityMotionPacket.class,
        ClientboundEntityEventPacket.class, ClientboundAnimatePacket.class, ClientboundHurtAnimationPacket.class,
        ClientboundSetPassengersPacket.class, ClientboundRemoveEntitiesPacket.class, ClientboundSetEntityLinkPacket.class,
        ClientboundTakeItemEntityPacket.class, ClientboundProjectilePowerPacket.class, ClientboundMoveMinecartPacket.class,
        ClientboundUpdateAttributesPacket.class
    ));
    /** The same for the values in {@link ClientboundSetEntityDataPacket}. */
    private static final Set<EntityDataSerializer<?>> VALUES = new ReferenceOpenHashSet<>(List.of(
        EntityDataSerializers.BYTE, EntityDataSerializers.INT, EntityDataSerializers.LONG, EntityDataSerializers.FLOAT,
        EntityDataSerializers.BOOLEAN, EntityDataSerializers.ROTATIONS, EntityDataSerializers.BLOCK_POS,
        EntityDataSerializers.OPTIONAL_BLOCK_POS, EntityDataSerializers.DIRECTION, EntityDataSerializers.OPTIONAL_UUID, EntityDataSerializers.POSE
    ));
    private static final byte[] FAILED = new byte[0];

    final Packet<?> packet;
    private volatile byte[] body; // two event loops may encode it at once, with the same result

    SharedPacket(final Packet<?> packet) {
        this.packet = packet;
    }

    static boolean isShareable(final Packet<?> packet) {
        if (packet.getClass() != ClientboundSetEntityDataPacket.class) {
            return TYPES.contains(packet.getClass());
        }
        for (final SynchedEntityData.DataValue<?> value : ((ClientboundSetEntityDataPacket) packet).packedItems()) {
            if (!VALUES.contains(value.serializer())) {
                return false;
            }
        }
        return true;
    }

    /** The packet's id and content, or null if it cannot be encoded: the normal path then handles the error. */
    @Nullable
    byte[] body(final Channel channel, final PacketEncoder<?> encoder) {
        byte[] body = this.body;
        if (body == null) {
            this.body = body = this.encode(channel, encoder);
        }
        return body == FAILED ? null : body;
    }

    private byte[] encode(final Channel channel, final PacketEncoder<?> encoder) {
        final ByteBuf buffer = channel.alloc().heapBuffer(64);
        try {
            encoder.weft$encode(this.packet, buffer);
            return ByteBufUtil.getBytes(buffer);
        } catch (final Exception e) {
            return FAILED;
        } finally {
            buffer.release();
        }
    }

    /** Verify mode: whether this player's encoder makes the same bytes. */
    void verify(final Channel channel, final PacketEncoder<?> encoder) {
        final byte[] body = this.body;
        Verify.check("sharedframes.bytes", Arrays.equals(this.encode(channel, encoder), body), () -> this.packet.type().toString());
    }
}
