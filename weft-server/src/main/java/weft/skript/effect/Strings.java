package weft.skript.effect;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.annotation.Nullable;

/** Short ways for questions about texts that Skript answers with patterns. */
public final class Strings {

    private static final boolean[] CODES = new boolean[128];

    static {
        for (final char c : "0123456789abcdefABCDEFklmnorKLMNOR".toCharArray()) {
            CODES[c] = true;
        }
    }

    private Strings() {
    }

    /**
     * What is left of a text without colours and formats, if they are all written as a sign and a letter. Null if anything else
     * in it could mean something: a tag, a colour by number, a sign that stands alone.
     *
     * @param known for the letters that are in the text
     */
    @Nullable
    public static String strip(final String text, final java.util.function.IntPredicate known) {
        final int length = text.length();
        int from = 0;
        StringBuilder out = null;
        for (int i = 0; i < length; ++i) {
            final char c = text.charAt(i);
            if (c == '<') {
                return null;
            }
            if (c != '&' && c != '\u00a7') {
                continue;
            }
            if (i + 1 == length) {
                return null;
            }
            final char code = text.charAt(i + 1);
            if (code >= CODES.length || !CODES[code] || !known.test(code)) {
                return null;
            }
            if (out == null) {
                out = new StringBuilder(length);
            }
            out.append(text, from, i);
            from = ++i + 1;
        }
        return out == null ? text : out.append(text, from, length).toString();
    }

    /** What Skript looked for last in texts, in small or capital letters. */
    private record Search(String what, Pattern pattern) {
    }

    private static final Search[] SEARCHES = new Search[64]; // a power of two

    /** Every {@code what} becomes {@code by}, in small or capital letters. */
    public static String replace(final String text, final String what, final String by) {
        final int hash = what.hashCode();
        final int place = (hash ^ hash >>> 6 ^ hash >>> 12) & SEARCHES.length - 1;
        Search search = SEARCHES[place];
        if (search == null || !search.what.equals(what)) {
            SEARCHES[place] = search = new Search(what, Pattern.compile("(?ui)" + Pattern.quote(what)));
        }
        return search.pattern.matcher(text).replaceAll(Matcher.quoteReplacement(by));
    }

    private record Small(String text, Locale locale, String small) {
    }

    private static final Small[] SMALL = new Small[1024]; // a power of two
    private static final int MAX_LENGTH = 256;

    /** {@code toLowerCase} of texts that are asked for again and again: the lore of items, the words that a script looks for there. */
    private static String small(final String text) {
        if (text.length() > MAX_LENGTH) {
            return text.toLowerCase();
        }
        final Locale locale = Locale.getDefault();
        final int hash = text.hashCode();
        final int place = (hash ^ hash >>> 10 ^ hash >>> 20) & SMALL.length - 1;
        final Small kept = SMALL[place];
        if (kept != null && kept.locale == locale && kept.text.equals(text)) {
            return kept.small;
        }
        final String small = text.toLowerCase(locale);
        SMALL[place] = new Small(text, locale, small);
        return small;
    }

    /** Whether the text contains the other one, in small or capital letters. */
    public static boolean contains(final String text, final String what) {
        return small(text).contains(small(what));
    }

    /** A number of only digits, maybe with a sign in front and a point in between. Null if it is something else, or long. */
    @Nullable
    public static Number number(final String text) {
        final int length = text.length();
        final int start = length != 0 && text.charAt(0) == '-' ? 1 : 0;
        if (length == start || length > 16) {
            return null;
        }
        int point = -1;
        int value = 0;
        for (int i = start; i < length; ++i) {
            final char c = text.charAt(i);
            if (c == '.' && point < 0 && i > start && i + 1 < length) {
                point = i;
            } else if (c < '0' || c > '9') {
                return null;
            } else if (point < 0) {
                value = value * 10 + c - '0';
            }
        }
        if (point >= 0) {
            return Double.parseDouble(text);
        }
        return length - start > 9 ? null : (Number) (start == 0 ? value : -value);
    }
}
