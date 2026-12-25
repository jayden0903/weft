package weft.text;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.util.Arrays;
import java.util.List;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The text of one player: whatever a plugin does to it, the original and the copies of the others stay as they were. */
class OwnTextTest {

    @BeforeAll
    static void start() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static byte[] bytes(final Component text) {
        final ByteBuf buffer = Unpooled.buffer();
        ComponentSerialization.TRUSTED_STREAM_CODEC.encode(new RegistryFriendlyByteBuf(buffer, RegistryAccess.EMPTY), text);
        return ByteBufUtil.getBytes(buffer);
    }

    /** As a script makes it. */
    private static Component ofScript(final String... words) {
        final BaseComponent[] parts = new BaseComponent[words.length];
        for (int i = 0; i < words.length; ++i) {
            parts[i] = new TextComponent(words[i]);
            parts[i].setColor(i % 2 == 0 ? net.md_5.bungee.api.ChatColor.RED : net.md_5.bungee.api.ChatColor.GRAY);
            parts[i].setBold(i % 3 == 0 ? Boolean.TRUE : null);
        }
        return BungeeText.toServer(parts);
    }

    private static void nothingShared(final Component a, final Component b) {
        assertNotSame(a, b);
        assertEquals(a.getSiblings().size(), b.getSiblings().size());
        for (int i = 0; i < a.getSiblings().size(); ++i) {
            nothingShared(a.getSiblings().get(i), b.getSiblings().get(i));
        }
    }

    private static List<Component> texts() {
        return List.of(ofScript("20"), ofScript("20", " / ", "20"), Component.literal("a").append(Component.literal("b").withStyle(ChatFormatting.BLUE)).append("c"),
            Component.empty().append("d"), Component.empty());
    }

    @Test
    void aCopySaysTheSame() {
        for (final Component text : texts()) {
            final Component copy = OwnText.of(text);
            assertNotNull(copy, text.toString());
            assertEquals(text, copy);
            nothingShared(text, copy);
            assertArrayEquals(bytes(text), bytes(copy), text.toString());
        }
    }

    @Test
    void whatIsDoneToACopyStaysThere() {
        for (final Component text : texts()) {
            final byte[] before = bytes(text);
            final Component changed = OwnText.of(text);
            final Component other = OwnText.of(text);
            ((MutableComponent) changed).setStyle(Style.EMPTY.withColor(ChatFormatting.DARK_PURPLE));
            for (final Component part : changed.getSiblings()) {
                ((MutableComponent) part).withStyle(ChatFormatting.OBFUSCATED);
            }
            final boolean grows = grows(text);
            assertEquals(grows, grows(changed), "a list can be changed or not, as in the original");
            assertArrayEquals(before, bytes(text));
            assertArrayEquals(before, bytes(other));
            assertFalse(Arrays.equals(before, bytes(changed)), text.toString());
        }
    }

    private static boolean grows(final Component text) {
        final Component copy = OwnText.of(text);
        try {
            copy.getSiblings().add(Component.literal("more"));
            assertFalse(copy.equals(text));
            return true;
        } catch (final UnsupportedOperationException e) {
            assertThrows(UnsupportedOperationException.class, () -> text.getSiblings().add(Component.literal("more")));
            return false;
        }
    }

    /** The bytes that many players share are those of the copy too, until somebody changes it. */
    @Test
    void aCopyUsesTheBytesOfTheOriginal() {
        ofScript("many", "times");
        final Component text = ofScript("many", "times"); // the second time is the first one that is remembered
        final Component copy = OwnText.of(text);
        final byte[] bytes = bytes(text);
        assertNotNull(WrittenText.of(copy));
        assertNotNull(WrittenText.of(copy).bytes());
        assertArrayEquals(bytes, bytes(copy));
        ((MutableComponent) copy.getSiblings().get(1)).withStyle(ChatFormatting.ITALIC);
        assertNull(WrittenText.of(copy).bytes());
        assertFalse(Arrays.equals(bytes, bytes(copy)));
        assertArrayEquals(bytes, bytes(text));
        assertArrayEquals(bytes, bytes(OwnText.of(text)));
    }

    @Test
    void whatIsNotKnownIsLeftToOthers() {
        assertNull(OwnText.of(Component.translatable("weft.test")));
        assertNull(OwnText.of(Component.literal("a").append(Component.keybind("key.jump"))));
        assertNull(OwnText.of(Component.literal("a").withStyle(style -> style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("b"))))));
    }
}
