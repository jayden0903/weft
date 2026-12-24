package weft.text;

import java.util.List;
import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.chat.ComponentSerializer;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.chat.contents.PlainTextContents;
import org.bukkit.craftbukkit.util.CraftChatMessage;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The server's text from the text of BungeeCord's chat library, which Skript and many plugins send. Paper writes it as
 * JSON and parses that again. Plain text with colours and formats is translated directly; everything else (click, hover,
 * insertion, font, other kinds of components, a missing text, deep trees) goes Paper's way, exceptions included.
 *
 * <p>The result has to be what the parser makes: lists of parts that cannot be changed, {@link Style#EMPTY} itself where
 * nothing is set, and the two {@link Boolean} constants, because {@link Style#isBold()} compares by identity.</p>
 */
public final class BungeeText {

    public static final Switch SWITCH = Switch.of("textbungee", true);

    private static final int MAX_DEPTH = 16;
    private static final int NO_COLOUR = 16;
    private static final ChatFormatting[] COLOURS = new ChatFormatting[16];
    /** By colour and the five flags, each unset, true or false. Styles cannot be changed, so two threads that fill the same place do no harm. */
    private static final Style[] STYLES = new Style[(NO_COLOUR + 1) * 243];

    static {
        for (int i = 0; i < COLOURS.length; ++i) {
            COLOURS[i] = ChatFormatting.getByCode("0123456789abcdef".charAt(i));
        }
    }

    private BungeeText() {
    }

    /** What {@code CraftChatMessage.fromJSON(ComponentSerializer.toString(parts))} returns. */
    public static Component toServer(final BaseComponent[] parts) {
        if (SWITCH.on() && parts != null) {
            final MutableComponent text = translate(parts);
            if (text != null) {
                if (Weft.VERIFY) {
                    final Component paper = paper(parts);
                    Verify.check("textbungee", SameText.same(paper, text), () -> paper + " but " + text);
                }
                if (WrittenText.SWITCH.on()) {
                    WrittenText.share(text);
                }
                return text;
            }
        }
        return paper(parts);
    }

    private static Component paper(final BaseComponent[] parts) {
        return CraftChatMessage.fromJSON(ComponentSerializer.toString(parts));
    }

    /** null: not a case for the short way. */
    static MutableComponent translate(final BaseComponent[] parts) {
        // More than one part: the library makes a component around them as well, and thereby their parent. A plugin can see that in getColor() later.
        return translate(parts.length == 1 ? parts[0] : new TextComponent(parts), 0);
    }

    private static MutableComponent translate(final BaseComponent from, final int depth) {
        if (from == null || from.getClass() != TextComponent.class || depth > MAX_DEPTH || from.getClickEvent() != null || from.getHoverEvent() != null
            || from.getInsertion() != null || from.getFontRaw() != null) {
            return null;
        }
        final String text = ((TextComponent) from).getText();
        if (text == null) {
            return null;
        }
        final Style style = style(from);
        if (style == null) {
            return null;
        }
        List<Component> parts = List.of();
        final List<BaseComponent> extra = from.getExtra();
        if (extra != null) {
            final int count = extra.size();
            if (count == 0) {
                return null; // the parser refuses an empty list
            }
            final Component[] translated = new Component[count];
            for (int i = 0; i < count; ++i) {
                if ((translated[i] = translate(extra.get(i), depth + 1)) == null) {
                    return null;
                }
            }
            parts = List.of(translated);
        }
        return new MutableComponent(PlainTextContents.create(text), parts, style);
    }

    private static Style style(final BaseComponent from) {
        int colour = NO_COLOUR;
        TextColor hex = null;
        final ChatColor set = from.getColorRaw();
        if (set != null) {
            final String code = set.toString();
            if (code.length() == 2) {
                colour = Character.digit(code.charAt(1), 16);
                if (colour < 0) {
                    return null; // a format or "reset" as a colour
                }
            } else {
                hex = TextColor.parseColor(set.getName()).result().orElse(null);
                if (hex == null) {
                    return null;
                }
            }
        }
        final int place = colour * 243 + state(from.isBoldRaw()) + 3 * state(from.isItalicRaw()) + 9 * state(from.isUnderlinedRaw())
            + 27 * state(from.isStrikethroughRaw()) + 81 * state(from.isObfuscatedRaw());
        Style style = STYLES[place];
        if (style == null) {
            STYLES[place] = style = make(colour, place % 243);
        }
        return hex == null ? style : style.withColor(hex);
    }

    private static int state(final Boolean flag) {
        return flag == null ? 0 : flag ? 1 : 2;
    }

    private static Boolean flag(final int state) {
        return state == 0 ? null : (Boolean) (state == 1);
    }

    private static Style make(final int colour, final int flags) {
        return (colour == NO_COLOUR ? Style.EMPTY : Style.EMPTY.withColor(COLOURS[colour])).withBold(flag(flags % 3)).withItalic(flag(flags / 3 % 3))
            .withUnderlined(flag(flags / 9 % 3)).withStrikethrough(flag(flags / 27 % 3)).withObfuscated(flag(flags / 81));
    }
}
