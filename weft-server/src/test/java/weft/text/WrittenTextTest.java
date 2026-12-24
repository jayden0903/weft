package weft.text;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.util.Arrays;
import java.util.Random;
import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.chat.ComponentSerializer;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class WrittenTextTest {

    @BeforeAll
    static void start() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        assumeTrue(BungeeText.SWITCH.enabled() && WrittenText.SWITCH.enabled());
    }

    private static TextComponent part(final String text, final ChatColor colour, final Boolean bold) {
        final TextComponent part = new TextComponent(text);
        part.setColor(colour);
        part.setBold(bold);
        return part;
    }

    private static BaseComponent[] message(final String name) {
        return new BaseComponent[]{part("[", ChatColor.DARK_GRAY, null), part(name, ChatColor.WHITE, false), part(" x ", ChatColor.of("#12ab9f"), true)};
    }

    private static byte[] write(final Component text) {
        final RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        buffer.writeByte(7); // a packet has something before the text
        ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buffer, text);
        return ByteBufUtil.getBytes(buffer);
    }

    private static byte[] paper(final BaseComponent[] message) {
        return write(Component.Serializer.fromJson(ComponentSerializer.toString(message), RegistryAccess.EMPTY));
    }

    @Test
    void bytesAreMadeOnceAndAreThoseOfPaper() {
        final byte[] expected = paper(message("once"));
        assertNull(((MutableComponent) BungeeText.toServer(message("once"))).weft$written, "a text for one player is not kept");
        final MutableComponent second = (MutableComponent) BungeeText.toServer(message("once"));
        final MutableComponent third = (MutableComponent) BungeeText.toServer(message("once"));
        assertNotSame(second, third, "every player gets an object of his own");
        assertNull(third.weft$written.bytes());
        assertArrayEquals(expected, write(second));
        assertNotNull(third.weft$written.bytes(), "the bytes are there for the next one");
        assertArrayEquals(expected, write(third));
    }

    @Test
    void whoChangesHisTextChangesOnlyHis() {
        BungeeText.toServer(message("changed"));
        final MutableComponent whole = (MutableComponent) BungeeText.toServer(message("changed"));
        final MutableComponent inside = (MutableComponent) BungeeText.toServer(message("changed"));
        final MutableComponent untouched = (MutableComponent) BungeeText.toServer(message("changed"));
        final byte[] expected = write(untouched);
        whole.withStyle(ChatFormatting.GOLD);
        ((MutableComponent) inside.getSiblings().get(1)).withStyle(ChatFormatting.ITALIC);
        for (final MutableComponent changed : new MutableComponent[]{whole, inside}) {
            final byte[] now = write(changed);
            assertFalse(Arrays.equals(expected, now));
            assertArrayEquals(write(Component.Serializer.fromJson(Component.Serializer.toJson(changed, RegistryAccess.EMPTY), RegistryAccess.EMPTY)), now);
        }
        assertArrayEquals(expected, write(untouched));
        assertArrayEquals(expected, write(BungeeText.toServer(message("changed"))));
    }

    /** A plugin changes its text after it was sent, while a network thread writes it: that one sees the new colour, but not yet that there is one. */
    @Test
    void aChangeWhileTheTextIsWrittenDoesNotReachTheOthers() throws Exception {
        final byte[] expected = paper(message("late"));
        BungeeText.toServer(message("late"));
        final MutableComponent own = (MutableComponent) BungeeText.toServer(message("late"));
        final Component other = BungeeText.toServer(message("late"));
        final java.lang.reflect.Field style = MutableComponent.class.getDeclaredField("style");
        style.setAccessible(true);
        style.set(own.getSiblings().get(1), net.minecraft.network.chat.Style.EMPTY.withColor(ChatFormatting.RED));
        write(own);
        assertArrayEquals(expected, write(other));
    }

    @Test
    void aPartOnItsOwnIsNotTheWhole() {
        BungeeText.toServer(message("part"));
        write(BungeeText.toServer(message("part"))); // now the bytes are there
        final Component whole = BungeeText.toServer(message("part"));
        final Component part = whole.getSiblings().get(1);
        assertArrayEquals(paper(new BaseComponent[]{part("part", ChatColor.WHITE, false)}), write(part));
        assertArrayEquals(paper(message("part")), write(whole));
    }

    @Test
    void aColourWithANameIsNotTheSameNumber() {
        final BaseComponent[] named = {part("a", ChatColor.RED, null)};
        final BaseComponent[] number = {part("a", ChatColor.of("#ff5555"), null)};
        for (int i = 0; i < 4; ++i) {
            assertArrayEquals(paper(named), write(BungeeText.toServer(named)));
            assertArrayEquals(paper(number), write(BungeeText.toServer(number)));
        }
    }

    @Test
    void manyTextsInAnyOrder() {
        final Random random = new Random(5);
        final ChatColor[] colours = {null, ChatColor.RED, ChatColor.GRAY, ChatColor.of("#ff5555"), ChatColor.of("#010203")};
        final Boolean[] flags = {null, true, false};
        int shared = 0;
        for (int i = 0; i < 20_000; ++i) {
            final BaseComponent[] message = new BaseComponent[1 + random.nextInt(2)];
            for (int j = 0; j < message.length; ++j) {
                message[j] = part(random.nextInt(4) == 0 ? "" : "t" + random.nextInt(3), colours[random.nextInt(colours.length)], flags[random.nextInt(3)]);
            }
            final MutableComponent text = (MutableComponent) BungeeText.toServer(message);
            if (text.weft$written != null && text.weft$written.bytes() != null) {
                ++shared;
            }
            assertArrayEquals(paper(message), write(text));
        }
        assertTrue(shared > 1000, "only " + shared + " times");
    }
}
