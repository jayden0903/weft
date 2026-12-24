package weft.text;

import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import weft.Verify;

/**
 * Text of Adventure from the text of BungeeCord's chat library, for plugins that have one and need the other. Adventure's own
 * serializer for this, which they bring along, writes JSON and parses it. As in {@link BungeeText} only for plain text with colours and formats.
 */
public final class PluginText {

    private static final int MAX_DEPTH = 16;
    private static final int NO_COLOUR = 16;
    private static final NamedTextColor[] COLOURS = {
        NamedTextColor.BLACK, NamedTextColor.DARK_BLUE, NamedTextColor.DARK_GREEN, NamedTextColor.DARK_AQUA, NamedTextColor.DARK_RED, NamedTextColor.DARK_PURPLE,
        NamedTextColor.GOLD, NamedTextColor.GRAY, NamedTextColor.DARK_GRAY, NamedTextColor.BLUE, NamedTextColor.GREEN, NamedTextColor.AQUA, NamedTextColor.RED,
        NamedTextColor.LIGHT_PURPLE, NamedTextColor.YELLOW, NamedTextColor.WHITE
    };
    private static final TextDecoration[] FORMATS = {TextDecoration.BOLD, TextDecoration.ITALIC, TextDecoration.UNDERLINED, TextDecoration.STRIKETHROUGH, TextDecoration.OBFUSCATED};
    /** By colour and the five flags. Styles cannot be changed, so two threads that fill the same place do no harm. */
    private static final Style[] STYLES = new Style[(NO_COLOUR + 1) * 243];

    private PluginText() {
    }

    /** What {@code BungeeComponentSerializer.get().deserialize(parts)} returns, or null if that has to be asked. */
    @Nullable
    public static Component fromBungee(final BaseComponent[] parts) {
        // More than one part: the library makes a component around them, and thereby their parent.
        return parts.length == 0 ? null : translate(parts.length == 1 ? parts[0] : new TextComponent(parts), 0);
    }

    /** Verify mode: what the serializer has made. */
    public static void verify(final Component text, final Component serialized) {
        Verify.check("skript.text", SameText.same(serialized, text), () -> serialized + " but " + text);
    }

    private static Component translate(final BaseComponent from, final int depth) {
        if (from == null || from.getClass() != TextComponent.class || depth > MAX_DEPTH || from.getClickEvent() != null || from.getHoverEvent() != null
            || from.getInsertion() != null || from.getFontRaw() != null) {
            return null;
        }
        final String text = ((TextComponent) from).getText();
        final Style style = style(from);
        if (text == null || style == null) {
            return null;
        }
        final Component root = Component.text(text, style);
        final List<BaseComponent> extra = from.getExtra();
        if (extra == null || extra.isEmpty()) {
            return extra == null ? root : null;
        }
        final List<Component> parts = new ArrayList<>(extra.size());
        for (int i = 0, size = extra.size(); i < size; ++i) {
            final Component part = translate(extra.get(i), depth + 1);
            if (part == null) {
                return null;
            }
            parts.add(part);
        }
        return root.children(parts);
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
                hex = TextColor.fromHexString(set.getName());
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
        return hex == null ? style : style.color(hex);
    }

    private static int state(final Boolean flag) {
        return flag == null ? 0 : flag ? 1 : 2;
    }

    private static Style make(final int colour, final int flags) {
        final Style.Builder style = Style.style();
        if (colour != NO_COLOUR) {
            style.color(COLOURS[colour]);
        }
        int rest = flags;
        for (final TextDecoration format : FORMATS) {
            if (rest % 3 != 0) {
                style.decoration(format, rest % 3 == 1);
            }
            rest /= 3;
        }
        return style.build();
    }
}
