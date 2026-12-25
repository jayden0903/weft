package weft.net;

import com.mojang.datafixers.util.Pair;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.util.Attribute;
import io.papermc.paper.adventure.PaperAdventure;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundBlockEventPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundBossEventPacket;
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
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundProjectilePowerPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetDefaultSpawnPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityLinkPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSetObjectivePacket;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.network.protocol.game.ClientboundSetScorePacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket;
import net.minecraft.network.syncher.EntityDataSerializer;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.text.OwnText;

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
        ClientboundLightUpdatePacket.class, ClientboundAddEntityPacket.class, ClientboundBundleDelimiterPacket.class, ClientboundSetTitlesAnimationPacket.class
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
    private static final Switch LANGUAGES = Switch.of("tapetexts", true);
    private static final Switch OWN_TEXTS = Switch.of("tape.owntexts", true);
    /**
     * Packets whose bytes depend on their content and on the language of the player, because the server translates text for him.
     * Many players have the same one.
     */
    private static final Set<Class<?>> TEXTS = new ReferenceOpenHashSet<>(List.of(
        ClientboundSetEquipmentPacket.class, ClientboundSetEntityDataPacket.class, ClientboundLevelParticlesPacket.class,
        ClientboundSystemChatPacket.class, ClientboundSetActionBarTextPacket.class, ClientboundSetTitleTextPacket.class, ClientboundSetSubtitleTextPacket.class,
        ClientboundBossEventPacket.class, ClientboundPlayerInfoUpdatePacket.class,
        ClientboundSetPlayerTeamPacket.class, ClientboundSetObjectivePacket.class, ClientboundSetScorePacket.class
    ));
    private static final int MAX_BYTES = (1 << 21) - 1; // the encoder refuses more, or sends something else instead
    private static final byte[] FAILED = new byte[0];

    final Packet<?> packet;
    /** Whether it is the same bytes for everybody. */
    final boolean shareable;
    /** Whether the server makes a new object of it for every player. Somebody may change what one player gets. */
    private final boolean ownObjects;
    /** Sent between two ticks, where Paper flushes every packet on its own: see {@link News}. */
    final boolean news;
    @Nullable
    private SharedPacket sameAsNews;
    private volatile SharedPacket[] parts; // of a bundle
    private SharedFrame frame; // of a packet that is compressed, or too long to be copied; two event loops may both make one
    private volatile byte[] body; // two event loops may encode it at once, with the same result
    // the same packet in different languages
    private volatile SharedPacket translated; // the first one
    private final boolean text; // this is one of them
    @Nullable
    private final Locale locale;
    @Nullable
    private final SharedPacket other; // the next one

    SharedPacket(final Packet<?> packet) {
        this(packet, false);
    }

    SharedPacket(final Packet<?> packet, final boolean ownObjects) {
        this(packet, ownObjects, false);
    }

    SharedPacket(final Packet<?> packet, final boolean ownObjects, final boolean news) {
        this.packet = packet;
        this.ownObjects = ownObjects;
        this.news = news;
        this.shareable = isShareable(packet);
        this.text = false;
        this.locale = null;
        this.other = null;
    }

    private SharedPacket(final Packet<?> packet, @Nullable final Locale locale, @Nullable final SharedPacket other) {
        this.packet = packet;
        this.ownObjects = false;
        this.news = false; // whoever has this one has the first one too
        this.shareable = true;
        this.text = true;
        this.locale = locale;
        this.other = other;
    }

    /** The thread that sends it: the same packet, sent between two ticks. */
    SharedPacket asNews() {
        if (this.news) {
            return this;
        }
        if (this.sameAsNews == null) {
            this.sameAsNews = new SharedPacket(this.packet, this.ownObjects, true);
        }
        return this.sameAsNews;
    }

    /** What players with this language get. Null if every player needs his own bytes. */
    @Nullable
    SharedPacket in(final Attribute<Locale> language) {
        if (!TEXTS.contains(this.packet.getClass()) || !LANGUAGES.on()) {
            return null;
        }
        final Locale locale = language.get();
        final SharedPacket found = find(this.translated, locale);
        if (found != null) {
            return found;
        }
        synchronized (this) {
            final SharedPacket first = this.translated;
            final SharedPacket now = find(first, locale);
            return now != null ? now : (this.translated = new SharedPacket(this.packet, locale, first));
        }
    }

    @Nullable
    private static SharedPacket find(@Nullable final SharedPacket first, @Nullable final Locale locale) {
        for (SharedPacket packet = first; packet != null; packet = packet.other) {
            if (Objects.equals(packet.locale, locale)) {
                return packet;
            }
        }
        return null;
    }

    /** For a connection where somebody looks at the objects. */
    Packet<?> object(final Connection connection) {
        if (!this.ownObjects) {
            return this.packet;
        }
        if (this.packet.getClass() == ClientboundBlockDestructionPacket.class) { // cracks that go away have the progress -1, which would come back from the bytes as 255
            final ClientboundBlockDestructionPacket cracks = (ClientboundBlockDestructionPacket) this.packet;
            return new ClientboundBlockDestructionPacket(cracks.getId(), cracks.getPos(), cracks.getProgress());
        }
        if (OWN_TEXTS.on()) {
            final Packet<?> own = own(this.packet);
            if (own != null) {
                if (Weft.VERIFY) {
                    this.verifyOwn(own, connection);
                }
                return own;
            }
        }
        try {
            PacketEncoder.weft$setLanguage(null); // it is translated after the plugins have seen it, as always
            return copy(this.packet, connection.weft$playProtocol);
        } catch (final Exception e) {
            return this.packet; // it cannot be encoded, and the pipeline knows what to do then
        }
    }

    /** A new packet that says the same, with a text that nothing else has. Null for all but texts that {@link OwnText} can copy. */
    @Nullable
    private static Packet<?> own(final Packet<?> packet) {
        if (packet instanceof final ClientboundSystemChatPacket chat) {
            final Component text = OwnText.of(chat.content());
            return text == null ? null : new ClientboundSystemChatPacket(text, chat.overlay());
        }
        if (packet instanceof final ClientboundSetActionBarTextPacket bar) {
            final Component text = OwnText.of(bar.text());
            return text == null ? null : new ClientboundSetActionBarTextPacket(text);
        }
        if (packet instanceof final ClientboundSetTitleTextPacket title) {
            final Component text = OwnText.of(title.text());
            return text == null ? null : new ClientboundSetTitleTextPacket(text);
        }
        if (packet instanceof final ClientboundSetSubtitleTextPacket title) {
            final Component text = OwnText.of(title.text());
            return text == null ? null : new ClientboundSetSubtitleTextPacket(text);
        }
        if (packet.getClass() == ClientboundSetTitlesAnimationPacket.class) {
            final ClientboundSetTitlesAnimationPacket times = (ClientboundSetTitlesAnimationPacket) packet;
            return new ClientboundSetTitlesAnimationPacket(times.getFadeIn(), times.getStay(), times.getFadeOut());
        }
        return null;
    }

    /** Verify mode: whether it has the bytes of the shared one, and no part of its text. */
    private void verifyOwn(final Packet<?> own, final Connection connection) {
        Verify.check("tape.owntexts", own != this.packet && Arrays.equals(bytes(own, connection), bytes(this.packet, connection)), () -> own + " instead of " + this.packet);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static byte[] bytes(final Packet<?> packet, final Connection connection) {
        PacketEncoder.weft$setLanguage(null);
        final ByteBuf buffer = Unpooled.buffer();
        ((StreamCodec) connection.weft$playProtocol.codec()).encode(buffer, packet);
        return ByteBufUtil.getBytes(buffer);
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
        return frame != null ? frame : (this.frame = new SharedFrame(this.packet, this.text, this.locale));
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
        if (packet.getClass() == ClientboundSystemChatPacket.class) {
            return TextBytes.isFixed(((ClientboundSystemChatPacket) packet).content());
        }
        if (packet.getClass() == ClientboundSetTitleTextPacket.class) {
            return TextBytes.isFixed(((ClientboundSetTitleTextPacket) packet).text());
        }
        if (packet.getClass() == ClientboundSetSubtitleTextPacket.class) {
            return TextBytes.isFixed(((ClientboundSetSubtitleTextPacket) packet).text());
        }
        if (packet.getClass() != ClientboundSetEntityDataPacket.class) {
            return TYPES.contains(packet.getClass());
        }
        for (final SynchedEntityData.DataValue<?> value : ((ClientboundSetEntityDataPacket) packet).packedItems()) {
            if (!VALUES.contains(value.serializer()) && !isFixedText(value.value())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isFixedText(final Object value) {
        return value instanceof final Component text ? TextBytes.isFixed(text) : value instanceof final Optional<?> maybe && (maybe.isEmpty() || maybe.get() instanceof final Component text && TextBytes.isFixed(text));
    }

    /** The packet's id and content, or null if it cannot be encoded: the normal path then handles the error. */
    @Nullable
    byte[] body(final Channel channel, final PacketEncoder<?> encoder) {
        byte[] body = this.body;
        if (body == null) {
            this.body = body = this.encode(channel, encoder, this.locale);
        }
        return body == FAILED ? null : body;
    }

    private byte[] encode(final Channel channel, final PacketEncoder<?> encoder, @Nullable final Locale locale) {
        final ByteBuf buffer = Scratch.take(channel.alloc());
        try {
            if (this.text) {
                encoder.weft$encode(this.packet, buffer, locale);
            } else {
                encoder.weft$encode(this.packet, buffer);
            }
            return buffer.readableBytes() > MAX_BYTES ? FAILED : ByteBufUtil.getBytes(buffer);
        } catch (final Exception e) {
            return FAILED;
        } finally {
            Scratch.back(buffer);
        }
    }

    /** Verify mode: whether this player's encoder makes the same bytes. */
    void verify(final Channel channel, final PacketEncoder<?> encoder) {
        final byte[] body = this.body;
        final Locale own = this.text ? channel.attr(PaperAdventure.LOCALE_ATTRIBUTE).get() : null;
        Verify.check(this.text ? "sharedframes.texts" : "sharedframes.bytes", Arrays.equals(this.encode(channel, encoder, own), body), () -> this.packet.type().toString());
    }
}
