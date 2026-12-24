package weft.text;

import java.util.Arrays;
import java.util.List;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;

/** Comparisons for the verify mode. They look at more than {@code equals}, which ignores for example whether a colour has a name. */
public final class SameText {

    private SameText() {
    }

    static boolean same(final Component[] a, final Component[] b) {
        return a.length == b.length && same(Arrays.asList(a), Arrays.asList(b));
    }

    private static boolean same(final List<Component> a, final List<Component> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); ++i) {
            if (!same(a.get(i), b.get(i))) {
                return false;
            }
        }
        return true;
    }

    /** For texts out of a codec: nobody appends to those without copying them first. */
    static boolean sameParsed(final Component a, final Component b) {
        if (a.getClass() != b.getClass() || a.getContents().getClass() != b.getContents().getClass() || !a.equals(b) || !same(a.getStyle(), b.getStyle())
            || a.getSiblings().size() != b.getSiblings().size()) {
            return false;
        }
        for (int i = 0; i < a.getSiblings().size(); ++i) {
            if (!sameParsed(a.getSiblings().get(i), b.getSiblings().get(i))) {
                return false;
            }
        }
        return true;
    }

    public static boolean same(final Component a, final Component b) {
        return a.getClass() == b.getClass() && a.getContents().getClass() == b.getContents().getClass() && a.getContents().equals(b.getContents())
            && same(a.getStyle(), b.getStyle()) && canGrow(a) == canGrow(b) && same(a.getSiblings(), b.getSiblings());
    }

    private static boolean same(final Style a, final Style b) {
        final TextColor x = a.getColor();
        final TextColor y = b.getColor();
        return a.equals(b) && a.isEmpty() == b.isEmpty() && (x == null || x.format == y.format && java.util.Objects.equals(x.name, y.name))
            && a.isBold() == b.isBold() && a.isItalic() == b.isItalic() && a.isUnderlined() == b.isUnderlined()
            && a.isStrikethrough() == b.isStrikethrough() && a.isObfuscated() == b.isObfuscated();
    }

    /** Whether {@code append} works. */
    private static boolean canGrow(final Component text) {
        return text.getSiblings() instanceof java.util.ArrayList<?>;
    }

    static boolean same(final net.kyori.adventure.text.Component a, final net.kyori.adventure.text.Component b) {
        if (a.getClass() != b.getClass() || !a.equals(b) || a.style().isEmpty() != b.style().isEmpty()
            || (a == net.kyori.adventure.text.Component.empty()) != (b == net.kyori.adventure.text.Component.empty()) || a.children().size() != b.children().size()) {
            return false;
        }
        for (int i = 0; i < a.children().size(); ++i) {
            if (!same(a.children().get(i), b.children().get(i))) {
                return false;
            }
        }
        return true;
    }
}
