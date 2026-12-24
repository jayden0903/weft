package weft.skript;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** The finished names of one place in a script, like <code>{mana::%uuid of player%}</code>, by the value between the percent signs. */
public final class Names {

    private static final int MOST = 1024;
    private static final int LONGEST_TEXT = 100;
    private static final String SEPARATOR = "::";

    /** Skript up to 2.14 drops empty parts at the end of a name, later versions keep them. Set before Skript runs. */
    static boolean keepEmptyEnd;

    /** Whether the names were made for variables whose case does not matter. */
    public final boolean insensitive;
    /** The one name of a place without percent signs, else null. */
    public final Name only;
    /** Which part is the value; -1 if there is not exactly one. */
    public final int value;
    private final ConcurrentHashMap<Object, Name> names;
    /** The last one that was asked for. Several threads may write this and what follows it: a wrong guess only costs a look into the map. */
    private Name last;

    /** A place without percent signs. */
    public Names(final boolean insensitive, final String only) {
        this.insensitive = insensitive;
        this.only = new Name(only, insensitive);
        this.value = -1;
        this.names = null;
    }

    public Names(final boolean insensitive, final int value) {
        this.insensitive = insensitive;
        this.only = null;
        this.value = value;
        this.names = value < 0 ? null : new ConcurrentHashMap<>();
    }

    /** Whether the same value gives the same text each time. */
    public static boolean isKey(final Object value) {
        return value instanceof UUID || value instanceof final String text && text.length() <= LONGEST_TEXT
            || value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte;
    }

    public Name get(final Object key) {
        final Name last = this.last;
        if (last != null) {
            if (last.key == key) {
                return last;
            }
            final Name next = last.next;
            if (next != null && next.key == key) {
                this.last = next;
                return next;
            }
        }
        final Name name = this.names.get(key);
        if (name != null) {
            if (last != null) {
                last.next = name;
            }
            this.last = name;
        }
        return name;
    }

    public Name put(final Object key, final String shown) {
        if (this.names.size() >= MOST) {
            this.names.clear();
            this.last = null;
        }
        final Name made = new Name(shown, this.insensitive);
        made.key = key;
        final Name other = this.names.putIfAbsent(key, made);
        return other == null ? made : other;
    }

    /** Whether joining the parts gives the name again. Splitting drops separators at the end. */
    public static boolean exact(final String name, final String[] parts) {
        int length = 2 * (parts.length - 1);
        for (final String part : parts) {
            length += part.length();
        }
        return length == name.length();
    }

    /** What Skript's own splitVariableName gives, which was {@code Pattern.compile("::", LITERAL).split(name)} at first. */
    public static String[] split(final String name) {
        final int first = name.indexOf(SEPARATOR);
        if (first < 0) {
            return new String[]{name};
        }
        final int second = name.indexOf(SEPARATOR, first + 2);
        if (second < 0 && first + 2 < name.length()) {
            return new String[]{name.substring(0, first), name.substring(first + 2)};
        }
        final List<String> parts = new ArrayList<>();
        int from = 0;
        for (int at = first; at >= 0; at = name.indexOf(SEPARATOR, from)) {
            parts.add(name.substring(from, at));
            from = at + 2;
        }
        parts.add(name.substring(from));
        int size = parts.size();
        while (!keepEmptyEnd && size > 0 && parts.get(size - 1).isEmpty()) {
            --size;
        }
        return parts.subList(0, size).toArray(new String[0]);
    }
}
