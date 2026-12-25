package weft.text;

import io.papermc.paper.adventure.AdventureComponent;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import org.bukkit.craftbukkit.CraftRegistry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The server's own text and the wrapper around a text of a plugin are equal or not as if the wrapper had been translated. */
class WrappedTextTest {

    @BeforeAll
    static void start() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        if (CraftRegistry.getMinecraftRegistry() == null) {
            CraftRegistry.setMinecraftRegistry(RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
        }
    }

    private static final List<Component> TEXTS = List.of(
        Component.empty(), Component.text(""), Component.text("7.5"), Component.text("7.5", NamedTextColor.RED), Component.text("", NamedTextColor.RED),
        Component.text("7.5", TextColor.color(0xff5555)), Component.text("7.5").decorate(TextDecoration.BOLD), Component.text("7").append(Component.text(".5")),
        Component.empty().append(Component.empty()), Component.text("7.5").clickEvent(ClickEvent.runCommand("/x")), Component.translatable("item.minecraft.stick"),
        Component.keybind("key.jump"), Component.text("7.5").insertion("x")
    );

    private static final List<net.minecraft.network.chat.Component> OWN = List.of(
        net.minecraft.network.chat.Component.empty(), net.minecraft.network.chat.Component.literal(""), net.minecraft.network.chat.Component.literal("7.5"),
        net.minecraft.network.chat.Component.literal("7.5").withStyle(ChatFormatting.RED), net.minecraft.network.chat.Component.literal("").withStyle(ChatFormatting.RED),
        net.minecraft.network.chat.Component.literal("7.5").withStyle(ChatFormatting.BOLD), net.minecraft.network.chat.Component.literal("7").append(".5"),
        net.minecraft.network.chat.Component.empty().append(net.minecraft.network.chat.Component.empty()), net.minecraft.network.chat.Component.translatable("item.minecraft.stick"),
        net.minecraft.network.chat.Component.keybind("key.jump")
    );

    @Test
    void bothWaysAsTranslated() {
        for (final Component text : TEXTS) {
            for (final net.minecraft.network.chat.Component own : OWN) {
                final boolean expected = own.equals(new AdventureComponent(text).deepConverted());
                assertEquals(expected, own.equals(new AdventureComponent(text)), () -> own + " and " + text);
                assertEquals(expected, new AdventureComponent(text).equals(own), () -> text + " and " + own);
            }
        }
    }

    @Test
    void textOnADisplayIsNotTranslated() {
        final AdventureComponent text = new AdventureComponent(Component.text("7.5", NamedTextColor.RED));
        assertEquals(false, net.minecraft.network.chat.Component.empty().equals(text));
        assertNull(text.deepConvertedIfPresent());
    }
}
