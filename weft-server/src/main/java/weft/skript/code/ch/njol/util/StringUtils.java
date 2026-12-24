package weft.skript.code.ch.njol.util;

import weft.Verify;
import weft.Weft;
import weft.compat.ClassTemplate.Replace;
import weft.skript.SkriptPatches;
import weft.skript.effect.Strings;

public abstract class StringUtils {

    private static native boolean weft$contains(String text, String what, boolean caseSensitive);

    @Replace
    public static boolean contains(final String text, final String what, final boolean caseSensitive) {
        if (caseSensitive || !SkriptPatches.TEXT.on()) {
            return weft$contains(text, what, caseSensitive);
        }
        final boolean contains = Strings.contains(text, what);
        if (Weft.VERIFY) {
            Verify.check("skript.text.contains", contains == weft$contains(text, what, false), () -> text + ": " + what + " " + contains);
        }
        return contains;
    }

    private static native String weft$replace(String text, String what, String by, boolean caseSensitive);

    @Replace
    public static String replace(final String text, final String what, final String by, final boolean caseSensitive) {
        if (caseSensitive || !SkriptPatches.TEXT.on()) {
            return weft$replace(text, what, by, caseSensitive);
        }
        final String replaced = Strings.replace(text, what, by);
        if (Weft.VERIFY) {
            final String expected = weft$replace(text, what, by, false);
            Verify.check("skript.text.replace", expected.equals(replaced), () -> expected + " but " + replaced);
        }
        return replaced;
    }
}
