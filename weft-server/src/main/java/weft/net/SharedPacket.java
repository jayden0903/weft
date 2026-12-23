package weft.net;

import com.mojang.datafixers.util.Pair;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundBlockEventPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundBundleDelimiterPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundMoveMinecartPacket;
import net.minecraft.network.protocol.game.ClientboundProjectilePowerPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.network.protocol.game.ClientboundSetDefaultSpawnPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityLinkPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket;
import net.minecraft.network.syncher.EntityDataSerializer;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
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
        ClientboundUpdateAttributesPacket.class,
        ClientboundSoundPacket.class, ClientboundSoundEntityPacket.class, ClientboundLevelEventPacket.class, ClientboundBlockEventPacket.class,
        ClientboundBlockDestructionPacket.class, ClientboundBlockUpdatePacket.class, ClientboundSectionBlocksUpdatePacket.class,
        ClientboundLightUpdatePacket.class, ClientboundAddEntityPacket.class, ClientboundBundleDelimiterPacket.class
    ));
    /** The same for the values in {@link ClientboundSetEntityDataPacket}. */
    private static final Set<EntityDataSerializer<?>> VALUES = new ReferenceOpenHashSet<>(List.of(
        EntityDataSerializers.BYTE, EntityDataSerializers.INT, EntityDataSerializers.LONG, EntityDataSerializers.FLOAT,
        EntityDataSerializers.BOOLEAN, EntityDataSerializers.ROTATIONS, EntityDataSerializers.BLOCK_POS,
        EntityDataSerializers.OPTIONAL_BLOCK_POS, EntityDataSerializers.DIRECTION, EntityDataSerializers.OPTIONAL_UUID, EntityDataSerializers.POSE
    ));
    /** And for what an item can have, of the things that worn and held items often have. */
    private static final Set<DataComponentType<?>> COMPONENTS = new ReferenceOpenHashSet<>(List.of(
        DataComponents.DAMAGE, DataComponents.ENCHANTMENTS, DataComponents.UNBREAKABLE, DataComponents.DYED_COLOR, DataComponents.REPAIR_COST,
        DataComponents.CUSTOM_MODEL_DATA, DataComponents.MAX_DAMAGE, DataComponents.HIDE_TOOLTIP
    ));
    private static final byte[] FAILED = new byte[0];

    final Packet<?> packet;
    /** Whether it is the same bytes for everybody. */
    final boolean shareable;
    /** Whether the server makes a new object of it for every player. Somebody may change what one player gets. */
    private final boolean ownObjects;
    private volatile SharedPacket[] parts; // of a bundle
    private SharedFrame frame; // of a packet that is compressed, or too long to be copied; two event loops may both make one
    private volatile byte[] body; // two event loops may encode it at once, with the same result

    SharedPacket(final Packet<?> packet) {
        this(packet, false);
    }

    SharedPacket(final Packet<?> packet, final boolean ownObjects) {
        this.packet = packet;
        this.ownObjects = ownObjects;
        this.shareable = isShareable(packet);
    }

    /** For a connection where somebody looks at the objects. */
    Packet<?> object(final Connection connection) {
        if (!this.ownObjects) {
            return this.packet;
        }
        try {
            return copy(this.packet, connection.weft$playProtocol);
        } catch (final Exception e) {
            return this.packet; // it cannot be encoded, and the pipeline knows what to do then
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Packet<?> copy(final Packet<?> packet, final ProtocolInfo<?> protocol) {
        if (packet instanceof final ClientboundBundlePacket bundle) {
            final List<Packet<? super ClientGamePacketListener>> parts = new ArrayList<>();
            for (final Packet<?> part : bundle.subPackets()) {
                parts.add((Packet<? super ClientGamePacketListener>) copy(part, protocol));
            }
            return new ClientboundBundlePacket(parts);
        }
        final ByteBuf buffer = Unpooled.buffer();
        ((StreamCodec) protocol.codec()).encode(buffer, packet);
        return (Packet<?>) protocol.codec().decode(buffer);
    }

    /** What the server makes of a bundle before it is encoded. Null if this is not one. */
    @Nullable
    SharedPacket[] parts(final StockPipeline pipeline) {
        SharedPacket[] parts = this.parts;
        if (parts == null && this.packet instanceof BundlePacket<?>) {
            final List<SharedPacket> found = new ArrayList<>();
            pipeline.encoder().weft$protocolInfo().bundlerInfo().unbundlePacket(this.packet, part -> found.add(new SharedPacket(part)));
            this.parts = parts = found.toArray(new SharedPacket[0]);
        }
        return parts;
    }

    SharedFrame frame() {
        final SharedFrame frame = this.frame;
        return frame != null ? frame : (this.frame = new SharedFrame(this.packet));
    }

    /** Whether {@code Connection.send} does nothing with the packet but to give it to the channel. */
    static boolean isPlain(final Packet<?> packet) {
        return PLAIN.get(packet.getClass());
    }

    private static final ClassValue<Boolean> PLAIN = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            // chunks, and what the server handles in a special way when it is sent
            if (type.getClassLoader() != Packet.class.getClassLoader() || !type.getName().startsWith("net.minecraft.network.protocol.")
                || type == ClientboundSetDefaultSpawnPositionPacket.class) {
                return false;
            }
            for (final Method method : Packet.class.getMethods()) {
                switch (method.getName()) {
                    case "isTerminal", "isReady", "getExtraPackets", "hasFinishListener", "onPacketDispatch", "onPacketDispatchFinish" -> {
                        try {
                            if (type.getMethod(method.getName(), method.getParameterTypes()).getDeclaringClass() != Packet.class) {
                                return false;
                            }
                        } catch (final NoSuchMethodException e) {
                            return false;
                        }
                    }
                    default -> {
                    }
                }
            }
            return true;
        }
    };

    static boolean isShareable(final Packet<?> packet) {
        if (packet.getClass() == ClientboundSetEquipmentPacket.class) {
            for (final Pair<EquipmentSlot, ItemStack> slot : ((ClientboundSetEquipmentPacket) packet).getSlots()) {
                for (final Map.Entry<DataComponentType<?>, Optional<?>> component : slot.getSecond().getComponentsPatch().entrySet()) {
                    if (!COMPONENTS.contains(component.getKey())) {
                        return false;
                    }
                }
            }
            return true;
        }
        if (packet.getClass() == ClientboundLevelParticlesPacket.class) { // Weft - heavy
            return !(((ClientboundLevelParticlesPacket) packet).getParticle() instanceof ItemParticleOption);
        }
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
