package weft.skript.code.ch.njol.skript.util.chat;

import java.util.List;
import weft.Verify;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.SkriptPatches;
import weft.skript.effect.Letter;
import weft.skript.effect.Letters;
import weft.skript.effect.Strings;

public class ChatMessages {

    static ChatCode[] colorChars;
    static LinkParseMode linkParseMode;
    public static boolean colorResetCodes;

    /** Counts up when Skript learns a code. */
    @Add
    private static volatile int weft$codes;

    private static native void weft$registerChatCode(ChatCode code);

    private static native void weft$addColorChar(char letter, ChatCode code);

    public static native List<MessageComponent> parse(String text);

    public static native MessageComponent[] parseToArray(String text);

    public static native List<MessageComponent> fromParsedString(String text);

    public static native void copyStyles(MessageComponent from, MessageComponent to);

    private static native String weft$stripStyles(String text);

    @Replace
    static void registerChatCode(final ChatCode code) {
        weft$registerChatCode(code);
        ++weft$codes;
    }

    @Replace
    static void addColorChar(final char letter, final ChatCode code) {
        weft$addColorChar(letter, code);
        ++weft$codes;
    }

    /** Changes when Skript would read a text in another way than before. */
    @Add
    public static int weft$state() {
        final Object links = linkParseMode;
        return weft$codes << 4 | (links == null ? 0 : ((Enum<?>) links).ordinal() + 1) << 1 | (colorResetCodes ? 1 : 0);
    }

    /** @param tags whether {@link #parse} reads it, else {@link #fromParsedString} */
    @Add
    public static Letter weft$letter(final String text, final boolean tags) {
        return Letters.get(text, weft$state() << 1 | (tags ? 1 : 0), () -> BungeeConverter.convert(tags ? parse(text) : fromParsedString(text)));
    }

    /** Whether the code after a sign changes nothing but how the text looks. One of a plugin could do anything. */
    @Add
    private static boolean weft$isStyle(final int letter) {
        final ChatCode code = colorChars[letter];
        return code == null || code instanceof SkriptChatCode || code.getColorCode() != null;
    }

    @Replace
    public static String stripStyles(final String text) {
        final String plain = SkriptPatches.TEXT.on() ? Strings.strip(text, ChatMessages::weft$isStyle) : null;
        if (plain == null) {
            return weft$stripStyles(text);
        }
        if (Weft.VERIFY) {
            final String expected = weft$stripStyles(text);
            Verify.check("skript.text.strip", expected.equals(plain), () -> text + " is " + expected + " but " + plain);
        }
        return plain;
    }
}
