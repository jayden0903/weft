package weft.net;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.papermc.paper.adventure.PaperAdventure;
import java.text.MessageFormat;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.translation.GlobalTranslator;
import net.kyori.adventure.translation.TranslationRegistry;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.server.Bootstrap;
import org.bukkit.craftbukkit.CraftRegistry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/** Text that the server translates for every player into his language. */
class SharedTextTest {

    private static ProtocolInfo<ClientGamePacketListener> play;

    @BeforeAll
    static void start() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        TapeConnectionTest.configure();
        final RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        if (CraftRegistry.getMinecraftRegistry() == null) {
            CraftRegistry.setMinecraftRegistry(registries);
        }
        play = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(registries));
        final TranslationRegistry texts = TranslationRegistry.create(Key.key("weft", "test"));
        texts.register("weft.test", Locale.GERMANY, new MessageFormat("Hallo"));
        texts.register("weft.test", Locale.FRANCE, new MessageFormat("Bonjour"));
        GlobalTranslator.translator().addSource(texts);
    }

    /** What Paper's encoder writes for a player with this language. */
    private static byte[] paper(final ClientboundSystemChatPacket packet, final Locale locale) {
        final EmbeddedChannel channel = new EmbeddedChannel(new PacketEncoder<>(play));
        channel.attr(PaperAdventure.LOCALE_ATTRIBUTE).set(locale);
        channel.writeOutbound(packet);
        final ByteBuf bytes = channel.readOutbound();
        try {
            return ByteBufUtil.getBytes(bytes);
        } finally {
            bytes.release();
        }
    }

    @Test
    void everybodyGetsHisLanguage() {
        final ClientboundSystemChatPacket packet = new ClientboundSystemChatPacket(Component.translatable("weft.test"), false);
        final SharedPacket shared = new SharedPacket(packet);
        final EmbeddedChannel channel = new EmbeddedChannel();
        final PacketEncoder<?> encoder = new PacketEncoder<>(play);
        for (final Locale locale : Arrays.asList(Locale.GERMANY, null, Locale.FRANCE, Locale.GERMANY, Locale.GERMAN, null)) {
            channel.attr(PaperAdventure.LOCALE_ATTRIBUTE).set(locale);
            final byte[] bytes = shared.in(channel.attr(PaperAdventure.LOCALE_ATTRIBUTE)).body(channel, encoder);
            assertArrayEquals(paper(packet, locale), bytes, String.valueOf(locale));
        }
        assertFalse(Arrays.equals(paper(packet, Locale.GERMANY), paper(packet, Locale.FRANCE)));
    }

    /** A plugin that is given an object of its own sees the text as the server has sent it, and not in the language of somebody else. */
    @Test
    void anObjectOfItsOwnIsNotTranslated() {
        final ClientboundSystemChatPacket packet = new ClientboundSystemChatPacket(Component.translatable("weft.test"), false);
        final Connection connection = new Connection(PacketFlow.SERVERBOUND);
        connection.weft$playProtocol = play;
        for (final Locale locale : List.of(Locale.GERMANY, Locale.FRANCE)) {
            paper(packet, locale); // for somebody else on this thread
            final ClientboundSystemChatPacket own = (ClientboundSystemChatPacket) new SharedPacket(packet, true).object(connection);
            assertInstanceOf(TranslatableContents.class, own.content().getContents(), own.content().toString());
        }
    }
}
