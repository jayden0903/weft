package weft.skript.effect;

import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.md_5.bungee.api.chat.BaseComponent;
import weft.Verify;
import weft.Weft;

/** The texts that scripts have used last. Damage numbers, warnings and headlines come again and again. */
public final class Letters {

    private static final int SIZE = 512; // a power of two
    private static final int MAX_LENGTH = 256;

    /** @param state how Skript reads texts: its settings, the codes that it knows, and whether it looks for tags in this one */
    private record Entry(String text, int state, Letter letter) {
    }

    // Two threads that write to one place do no harm, everybody gets a whole object.
    private static final Entry[] ENTRIES = new Entry[SIZE];

    private Letters() {
    }

    /** @param reader Skript's way */
    public static Letter get(final String text, final int state, final Supplier<BaseComponent[]> reader) {
        if (text.length() > MAX_LENGTH) {
            return new Letter(reader.get());
        }
        final int hash = text.hashCode() * 31 + state;
        final int place = (hash ^ hash >>> 9 ^ hash >>> 18) & SIZE - 1;
        final Entry known = ENTRIES[place];
        if (known != null && known.state == state && known.text.equals(text)) {
            check(known.letter, reader);
            return known.letter;
        }
        final Letter letter = new Letter(reader.get());
        ENTRIES[place] = new Entry(text, state, letter);
        return letter;
    }

    private static void check(final Letter letter, final Supplier<BaseComponent[]> reader) {
        if (Weft.VERIFY) {
            final BaseComponent[] parts = reader.get();
            Verify.check("skript.letters", letter.sameAs(parts), () -> BaseComponent.toPlainText(parts));
        }
    }

    /** The last text of a place in a script with something put into it. */
    public record Filled(String[] values, int state, Letter letter) {

        /** The same text if the same is put into it again. */
        @Nullable
        public static Letter find(@Nullable final Filled last, final String[] values, final int state, final Supplier<BaseComponent[]> reader) {
            if (last == null || last.state != state || !java.util.Arrays.equals(last.values, values)) {
                return null;
            }
            check(last.letter, reader);
            return last.letter;
        }
    }
}
