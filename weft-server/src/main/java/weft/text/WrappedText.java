package weft.text;

import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.VirtualComponent;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.PlainTextContents;
import weft.Switch;
import weft.entity.ClassInfo;

/**
 * Questions about a text of a plugin that the server has only wrapped. To compare it, or to see whether it is a mere string, the
 * wrapper translates it with two codecs, and that is all the translation is needed for: a new text on a display is compared
 * with the old one, and what goes to the players is written from the plugin's text. For plain text with colours and formats the answer
 * can be read from the text itself, because the codecs translate it part by part.
 */
public final class WrappedText {

    public static final Switch SWITCH = Switch.of("wrappedtext", true);
    /** The same if the server's own text is asked whether it equals the wrapper. */
    public static final Switch REVERSE = Switch.of("wrappedtext.reverse", true);

    public static final int DIFFERENT = -1;
    /** The codecs have to be asked. */
    public static final int UNKNOWN = 0;
    public static final int EQUAL = 1;

    private static final int MAX_DEPTH = 16;

    private WrappedText() {
    }

    /** Whether the translation of a text equals the translation of another. */
    public static int compare(final Component text, final Component other) {
        if (!isPlain(text, 0) || text != other && !isPlain(other, 0)) {
            return UNKNOWN;
        }
        return text == other ? EQUAL : compareParts(text, other);
    }

    /** Whether the translation of a text equals a text of the server. */
    public static int compare(final Component text, final net.minecraft.network.chat.Component other) {
        if (other.getClass() != MutableComponent.class || !isPlain(text, 0)) {
            return UNKNOWN;
        }
        final String content = ((TextComponent) text).content();
        if (!(other.getContents() instanceof final PlainTextContents contents) || !PlainTextContents.create(content).equals(contents)) {
            return DIFFERENT;
        }
        final int parts = other.getSiblings().size();
        if (parts != text.children().size()) {
            return DIFFERENT;
        }
        return parts == 0 && text.style().isEmpty() && other.getStyle().isEmpty() ? EQUAL : UNKNOWN;
    }

    /** What {@code tryCollapseToString} of the translation returns. Only if {@link #isPlain(Component)}. */
    public static String collapse(final Component text) {
        return text.children().isEmpty() && text.style().isEmpty() ? ((TextComponent) text).content() : null;
    }

    /** Whether this is text with nothing but colours and formats. */
    public static boolean isPlain(final Component text) {
        return isPlain(text, 0);
    }

    private static boolean isPlain(final Component text, final int depth) {
        if (!(text instanceof TextComponent) || text instanceof VirtualComponent || !ClassInfo.isVanilla(text.getClass()) || depth > MAX_DEPTH) {
            return false;
        }
        final Style style = text.style();
        if (style.clickEvent() != null || style.hoverEvent() != null || style.insertion() != null || style.font() != null || style.shadowColor() != null) {
            return false;
        }
        final List<Component> parts = text.children();
        for (int i = 0, size = parts.size(); i < size; ++i) {
            if (!isPlain(parts.get(i), depth + 1)) {
                return false;
            }
        }
        return true;
    }

    private static int compareParts(final Component a, final Component b) {
        if (!((TextComponent) a).content().equals(((TextComponent) b).content()) || !same(a.style(), b.style())) {
            return DIFFERENT;
        }
        final List<Component> parts = a.children();
        final List<Component> others = b.children();
        if (parts.size() != others.size()) {
            return DIFFERENT;
        }
        for (int i = 0, size = parts.size(); i < size; ++i) {
            if (compareParts(parts.get(i), others.get(i)) != EQUAL) {
                return DIFFERENT;
            }
        }
        return EQUAL;
    }

    private static boolean same(final Style a, final Style b) {
        final TextColor x = a.color();
        final TextColor y = b.color();
        // a named colour and the same one by number are equal for the server
        return a == b || (x == null ? y == null : y != null && x.value() == y.value()) && a.decorations().equals(b.decorations());
    }
}
