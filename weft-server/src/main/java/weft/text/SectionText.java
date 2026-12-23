package weft.text;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.chat.contents.PlainTextContents;
import weft.Switch;

/**
 * Text with section signs to the server's text and back, for {@code CraftChatMessage}: names, lore, titles of windows,
 * prefixes of teams, {@code sendMessage(String)}. Reads without patterns and writes without streams. As soon as there could
 * be a link in the text, Paper's pattern decides.
 */
public final class SectionText {

    public static final Switch SWITCH = Switch.of("textsection", true);

    private static final char MARK = '\u00A7';
    private static final String CODES = "0123456789abcdefklmnorx";
    private static final int OBFUSCATED = 16, BOLD = 17, STRIKETHROUGH = 18, UNDERLINED = 19, ITALIC = 20, HEX = 22;
    private static final ChatFormatting[] FORMATS = new ChatFormatting[HEX];
    /** The styles a colour starts with, as in {@code CraftChatMessage.StringMessage}. */
    private static final Style NEXT = Style.EMPTY.withItalic(false);
    private static final Style FIRST = Style.EMPTY.withBold(false).withItalic(false).withUnderlined(false).withStrikethrough(false).withObfuscated(false);

    static {
        for (int i = 0; i < FORMATS.length; ++i) {
            FORMATS[i] = ChatFormatting.getByCode(CODES.charAt(i));
        }
    }

    private SectionText() {
    }

    /** One component per line, or null: not a case for the short way. */
    public static Component[] read(final String message, final boolean keepNewlines) {
        if (message == null || mayHaveLink(message)) {
            return null;
        }
        final int length = message.length();
        final List<Component> lines = new ArrayList<>(1);
        MutableComponent line = Component.empty();
        lines.add(line);
        Style style = Style.EMPTY;
        int from = 0; // start of the text that is not in the result yet
        int digits = -1; // read so far of a hex colour, -1 if there is none
        int rgb = 0;
        boolean pending = false; // a code after which there was no text yet
        boolean first = true;
        for (int i = 0; i < length; ++i) {
            final char c = message.charAt(i);
            int code = -1;
            if (c == MARK) {
                if (i + 1 == length) {
                    break;
                }
                char after = message.charAt(i + 1);
                if (after >= 'A' && after <= 'Z') {
                    after += 'a' - 'A';
                }
                if ((code = CODES.indexOf(after)) < 0) {
                    continue;
                }
            } else if (c != '\n' || keepNewlines) {
                continue;
            }
            if (i > from || code < 0 && pending) {
                if (i > from) {
                    pending = false;
                }
                if (line == null) {
                    lines.add(line = Component.empty());
                }
                line.append(Component.literal(message.substring(from, i)).setStyle(style));
            }
            if (code < 0) {
                line = null;
                from = i + 1;
                continue;
            }
            if (code == HEX) {
                digits = 0;
                rgb = 0;
            } else if (digits >= 0) {
                if (code >= 16) {
                    return null;
                }
                rgb = rgb << 4 | code;
                if (++digits == 6) {
                    style = FIRST.withColor(TextColor.fromRgb(rgb));
                    digits = -1;
                }
            } else {
                switch (code) {
                    case OBFUSCATED -> style = style.withObfuscated(Boolean.TRUE);
                    case BOLD -> style = style.withBold(Boolean.TRUE);
                    case STRIKETHROUGH -> style = style.withStrikethrough(Boolean.TRUE);
                    case UNDERLINED -> style = style.withUnderlined(Boolean.TRUE);
                    case ITALIC -> style = style.withItalic(Boolean.TRUE);
                    default -> {
                        style = colour(style, first ? FIRST : NEXT, FORMATS[code]);
                        first = false;
                    }
                }
            }
            pending = true;
            from = ++i + 1;
        }
        if (from < length || pending) {
            if (line == null) {
                lines.add(line = Component.empty());
            }
            line.append(Component.literal(message.substring(from)).setStyle(style));
        }
        return lines.toArray(new Component[0]);
    }

    private static Style colour(final Style before, final Style start, final ChatFormatting colour) {
        Style style = start.withColor(colour);
        if (start == FIRST) {
            return style; // turns everything off already
        }
        if (before.isBold()) {
            style = style.withBold(false);
        }
        if (before.isObfuscated()) {
            style = style.withObfuscated(false);
        }
        if (before.isStrikethrough()) {
            style = style.withStrikethrough(false);
        }
        if (before.isUnderlined()) {
            style = style.withUnderlined(false);
        }
        return style;
    }

    /** Whether there is a dot with two characters of a name before it and two letters after it. Every link the pattern can find has one. */
    private static boolean mayHaveLink(final String message) {
        for (int dot = message.indexOf('.', 2); dot >= 0; dot = message.indexOf('.', dot + 1)) {
            if (dot + 2 < message.length() && isLetter(message.charAt(dot + 1)) && isLetter(message.charAt(dot + 2)) && isName(message.charAt(dot - 1)) && isName(message.charAt(dot - 2))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isLetter(final char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
    }

    private static boolean isName(final char c) {
        return isLetter(c) || c >= '0' && c <= '9' || c == '_' || c == '-' || c == '.';
    }

    /** The text with section signs. {@code from} is no {@code AdventureComponent} itself. */
    public static String write(final Component from) {
        final StringBuilder out = new StringBuilder(64);
        write(from, out, false);
        return out.toString();
    }

    /** @return whether a colour or format holds at the end */
    private static boolean write(final Component from, final StringBuilder out, final boolean formatBefore) {
        boolean format = formatBefore;
        final Style style = from.getStyle();
        final TextColor colour = style.getColor();
        if (colour != null) {
            if (colour.format != null) {
                out.append(MARK).append(colour.format.code);
            } else {
                out.append(MARK).append('x');
                for (int shift = 20; shift >= 0; shift -= 4) {
                    final int digit = colour.getValue() >> shift & 15;
                    out.append(MARK).append((char) (digit < 10 ? '0' + digit : 'A' + digit - 10));
                }
            }
            format = true;
        } else if (format && from.getContents() != PlainTextContents.EMPTY) {
            out.append(MARK).append('r');
            format = false;
        }
        if (!style.isEmpty()) {
            if (style.isBold()) {
                out.append(MARK).append('l');
                format = true;
            }
            if (style.isItalic()) {
                out.append(MARK).append('o');
                format = true;
            }
            if (style.isUnderlined()) {
                out.append(MARK).append('n');
                format = true;
            }
            if (style.isStrikethrough()) {
                out.append(MARK).append('m');
                format = true;
            }
            if (style.isObfuscated()) {
                out.append(MARK).append('k');
                format = true;
            }
        }
        if (from.getContents() instanceof final PlainTextContents.LiteralContents text) {
            out.append(text.text());
        } else {
            from.getContents().visit(text -> {
                out.append(text);
                return Optional.empty();
            });
        }
        final List<Component> parts = from.getSiblings();
        for (int i = 0; i < parts.size(); ++i) {
            format = write(parts.get(i), out, format);
        }
        return format;
    }

    public static boolean same(final Component[] a, final Component[] b) {
        return SameText.same(a, b);
    }
}
