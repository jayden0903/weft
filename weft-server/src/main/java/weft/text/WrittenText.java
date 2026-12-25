package weft.text;

import io.netty.buffer.ByteBuf;
import java.util.Arrays;
import java.util.List;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.chat.contents.PlainTextContents;
import org.jspecify.annotations.Nullable;
import weft.Switch;
import weft.Verify;

/**
 * The bytes of a text that many players get, made once. A script that tells everybody about a kill makes a text of its own
 * for each player, and each of them was turned into tags and then into bytes.
 *
 * <p>Every player still gets an object of his own, only the bytes belong to all that say the same. A text that somebody
 * changes on its way to the player ({@link MutableComponent#setStyle} is the only way, its list of parts is fixed) does not
 * use them any more.</p>
 *
 * <p>Only for the plain text of {@link BungeeText}: it is the same for every language and every registry.</p>
 */
public final class WrittenText {

    public static final Switch SWITCH = Switch.of("textonce", true);

    private static final int SIZE = 64; // a power of two
    private static final int MAX_BYTES = 1 << 14;
    /** What came last, by hash. Threads may overwrite each other's places, that only costs the bytes. */
    private static final Said[] LAST = new Said[SIZE];

    /** One wording. The copy never leaves this class, so nobody can change it. */
    private static final class Said {

        final int hash;
        /** null as long as it was said only once */
        final @Nullable Component copy;
        volatile byte @Nullable [] bytes;

        Said(final int hash, final @Nullable Component copy) {
            this.hash = hash;
            this.copy = copy;
        }
    }

    private final Said said;
    private final Component whole;
    private boolean changed;

    private WrittenText(final Said said, final Component whole) {
        this.said = said;
        this.whole = whole;
    }

    /** Null if the text has no shared bytes, or if it is a part that somebody took out to send it alone. */
    public static @Nullable WrittenText of(final Component text) {
        final WrittenText written = text instanceof final MutableComponent mutable ? mutable.weft$written : null;
        return written != null && written.whole == text ? written : null;
    }

    /** From {@link MutableComponent#setStyle}, also for a part of the text. */
    public void change() {
        this.changed = true;
    }

    /**
     * Remembers the wording of a new text that nobody else has yet.
     *
     * @param text a text whose parts are all {@link MutableComponent}s with plain contents and fixed lists
     */
    static void share(final MutableComponent text) {
        final int hash = hash(text);
        final int place = hash & SIZE - 1;
        Said said = LAST[place];
        if (said == null || said.hash != hash) {
            LAST[place] = new Said(hash, null); // most texts are for one player
            return;
        }
        if (said.copy == null || !same(said.copy, text)) {
            LAST[place] = said = new Said(hash, copy(text));
        }
        mark(text, new WrittenText(said, text));
    }

    /** The copy says the same as the text, so it has the same bytes as long as nobody changes it. */
    static void follow(final MutableComponent text, final MutableComponent copy) {
        final WrittenText written = of(text);
        if (written != null && !written.changed && SWITCH.on()) {
            mark(copy, new WrittenText(written.said, copy));
        }
    }

    private static void mark(final MutableComponent text, final WrittenText written) {
        text.weft$written = written;
        final List<Component> parts = text.getSiblings();
        for (int i = 0, count = parts.size(); i < count; ++i) {
            mark((MutableComponent) parts.get(i), written);
        }
    }

    /** The bytes, or null if there are none yet or the text was changed. */
    public byte @Nullable [] bytes() {
        return this.changed ? null : this.said.bytes;
    }

    /**
     * What to write while there are no bytes: the copy, which nobody can change. So a plugin that changes its text while a network
     * thread writes it can only get its own player something else, as in Paper, and not all who are told the same.
     */
    public Component source(final Component text) {
        return this.changed ? text : this.said.copy;
    }

    /** {@code source} was written behind {@code start}. */
    public void written(final Component source, final ByteBuf buffer, final int start) {
        final byte[] before = this.said.bytes;
        if (source == this.said.copy) {
            if (before == null && buffer.writerIndex() - start <= MAX_BYTES) {
                this.said.bytes = behind(buffer, start);
            }
        } else if (weft.Weft.VERIFY && before != null && !this.changed) {
            Verify.check("textonce", Arrays.equals(before, behind(buffer, start)), source::toString);
        }
    }

    private static byte[] behind(final ByteBuf buffer, final int start) {
        final byte[] bytes = new byte[buffer.writerIndex() - start];
        buffer.getBytes(start, bytes);
        return bytes;
    }

    private static int hash(final Component text) {
        final TextColor colour = text.getStyle().getColor();
        int hash = ((PlainTextContents) text.getContents()).text().hashCode() * 31 + (colour == null ? 0 : colour.getValue() + 1);
        final List<Component> parts = text.getSiblings();
        for (int i = 0, count = parts.size(); i < count; ++i) {
            hash = hash * 31 + hash(parts.get(i));
        }
        return hash ^ hash >>> 16;
    }

    private static boolean same(final Component a, final Component b) {
        final List<Component> x = a.getSiblings();
        final List<Component> y = b.getSiblings();
        if (x.size() != y.size() || !((PlainTextContents) a.getContents()).text().equals(((PlainTextContents) b.getContents()).text()) || !same(a.getStyle(), b.getStyle())) {
            return false;
        }
        for (int i = 0, count = x.size(); i < count; ++i) {
            if (!same(x.get(i), y.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean same(final Style a, final Style b) {
        // a colour with a name and the same colour as a number are written differently
        return a == b || a.equals(b) && (a.getColor() == null || a.getColor().serialize().equals(b.getColor().serialize()));
    }

    private static Component copy(final Component text) {
        final List<Component> parts = text.getSiblings();
        final Component[] copies = new Component[parts.size()];
        for (int i = 0; i < copies.length; ++i) {
            copies[i] = copy(parts.get(i));
        }
        return new MutableComponent(text.getContents(), List.of(copies), text.getStyle());
    }
}
