package weft.net;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.world.item.component.ItemLore;
import org.jspecify.annotations.Nullable;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The bytes of the names and the lore of items that were sent last. A sword goes to everybody who sees its owner, again
 * whenever somebody comes near, and lies in the chests that players open. All copies of an item share these two objects,
 * but each packet turned them into tags and the tags into bytes again. Here that is done once for each object.
 *
 * <p>Only for texts that are the same in every language and for every registry ({@link TextBytes#isFixed}). Such a text is
 * made of parts that can not change, but a part can get another style or more parts, and the list of a lore can belong to
 * a plugin's item meta. So the bytes are only used while the text consists of exactly the parts that were written.</p>
 *
 * <p>A plugin that changes an item through its meta, a script that wears out a sword, makes a new text that says the same
 * each time. So a second table finds the bytes by what a text says: by things that can not change, see {@link #says}.</p>
 */
public final class ItemBytes {

    public static final Switch SWITCH = Switch.of("itembytes", true);

    private static final int SIZE = 4096; // a power of two
    /** A text may be in any of so many places, or two that everybody sees could take the place from each other all the time. */
    private static final int WAYS = 4;
    private static final int MAX_BYTES = 1 << 13;

    /**
     * @param text  a {@link Component} or an {@link ItemLore}, not kept alive
     * @param parts all it consists of, see {@link #parts}
     */
    private record Entry(WeakReference<Object> text, Object[] parts, byte[] bytes) {
    }

    private static final Switch EQUAL = Switch.of("itembytes.equal", true);

    /** @param says see {@link #says} */
    private record Same(int hash, Object[] says, byte[] bytes) {
    }

    private static final @Nullable Same[] SAME = new Same[SIZE >> 1]; // as the one below

    /** For all threads. An entry never changes; if two write at once, one of them has to write its text again. */
    private static final @Nullable Entry[] ENTRIES = new Entry[SIZE];
    /** Which of its places the next text takes. Exact counting is not needed. */
    private static int turn;

    private ItemBytes() {
    }

    public static <T> void encode(final RegistryFriendlyByteBuf buffer, final DataComponentType<T> type, final T value) {
        if (type != DataComponents.LORE && type != DataComponents.CUSTOM_NAME && type != DataComponents.ITEM_NAME || !SWITCH.on()) {
            type.streamCodec().encode(buffer, value);
            return;
        }
        final Entry entry = find(value);
        final boolean found = entry != null && consistsOf(value, entry.parts);
        if (found && !Weft.VERIFY) {
            buffer.writeBytes(entry.bytes);
            return;
        }
        final Object[] parts = found ? null : parts(value);
        final Object[] says = parts != null && EQUAL.on() ? says(type, value, parts) : null;
        final int hash = says == null ? 0 : Arrays.hashCode(says);
        final byte[] same = says == null ? null : same(hash, says);
        if (same != null && !Weft.VERIFY) {
            buffer.writeBytes(same);
            put(new Entry(new WeakReference<>(value), parts, same), place(value), value);
            return;
        }
        final int start = buffer.writerIndex();
        type.streamCodec().encode(buffer, value);
        final int length = buffer.writerIndex() - start;
        if (found) {
            Verify.check("itembytes", Arrays.equals(entry.bytes, behind(buffer, start, length)), value::toString);
        } else if (parts != null && length <= MAX_BYTES && consistsOf(value, parts)) { // it may have changed meanwhile
            final byte[] bytes = behind(buffer, start, length);
            put(new Entry(new WeakReference<>(value), parts, bytes), place(value), value);
            if (same != null) {
                Verify.check("itembytes.equal", Arrays.equals(same, bytes), value::toString);
            } else if (says != null) {
                final int place = hash(hash);
                int free = place + (turn++ & WAYS - 1);
                for (int i = place; i < place + WAYS; ++i) {
                    if (SAME[i] == null) {
                        free = i;
                        break;
                    }
                }
                SAME[free] = new Same(hash, says, bytes);
            }
        }
    }

    private static int hash(final int hash) {
        return (hash * 0x9E3779B9 >>> 16) & SAME.length - WAYS;
    }

    private static byte @Nullable [] same(final int hash, final Object[] says) {
        final int place = hash(hash);
        for (int i = place; i < place + WAYS; ++i) {
            final Same same = SAME[i];
            if (same != null && same.hash == hash && Arrays.equals(same.says, says)) {
                return same.bytes;
            }
        }
        return null;
    }

    /**
     * What decides about the bytes, and nothing of it can change: instead of each part its content, and beside each style whether its color has a name, because a color
     * with a name equals the same one without.
     */
    private static Object[] says(final Object type, final Object text, final Object[] parts) {
        final Object[] out = new Object[parts.length * 2 + 2];
        out[0] = type;
        out[1] = text instanceof final Component component ? content(component) : null;
        for (int i = 0; i < parts.length; ++i) {
            final Object part = parts[i];
            if (part instanceof final Component component) {
                out[2 * i + 2] = content(component);
            } else {
                out[2 * i + 2] = part;
                if (part instanceof final Style style && style.getColor() != null) {
                    out[2 * i + 3] = style.getColor().format;
                }
            }
        }
        return out;
    }

    private static Object content(final Component text) {
        return text instanceof final io.papermc.paper.adventure.AdventureComponent wrapper ? wrapper.adventure$component() : text.getContents();
    }

    /** The first of its places. */
    private static int place(final Object text) {
        return System.identityHashCode(text) & SIZE - WAYS;
    }

    private static @Nullable Entry find(final Object text) {
        final int place = place(text);
        for (int i = place; i < place + WAYS; ++i) {
            final Entry entry = ENTRIES[i];
            if (entry != null && entry.text.refersTo(text)) {
                return entry;
            }
        }
        return null;
    }

    private static void put(final Entry entry, final int place, final Object text) {
        int free = -1;
        for (int i = place; i < place + WAYS; ++i) {
            final Entry there = ENTRIES[i];
            if (there == null || there.text.refersTo(null)) {
                free = i;
            } else if (there.text.refersTo(text)) {
                free = i; // it was another text when these bytes were written
                break;
            }
        }
        ENTRIES[free >= 0 ? free : place + (turn++ & WAYS - 1)] = entry;
    }

    private static byte[] behind(final RegistryFriendlyByteBuf buffer, final int start, final int length) {
        final byte[] bytes = new byte[length];
        buffer.getBytes(start, bytes);
        return bytes;
    }

    /** Whether the bytes of this object are there. For tests. */
    static boolean has(final Object text) {
        final Entry entry = find(text);
        return entry != null && consistsOf(text, entry.parts);
    }

    /**
     * Everything that a text consists of and that somebody could replace: of a lore its lines, of a line its style and its
     * parts. What a part says belongs to the part and never changes. Null if the bytes can not be kept.
     */
    private static Object @Nullable [] parts(final Object text) {
        final List<Object> out = new ArrayList<>();
        if (text instanceof final ItemLore lore) {
            for (final Component line : lore.lines()) {
                if (!TextBytes.isFixed(line)) {
                    return null;
                }
                out.add(line);
                add(line, out);
            }
        } else {
            if (!TextBytes.isFixed((Component) text)) {
                return null;
            }
            add((Component) text, out);
        }
        return out.toArray();
    }

    private static void add(final Component text, final List<Object> out) {
        if (text instanceof final MutableComponent mutable) {
            out.add(mutable.getStyle());
            final List<Component> siblings = mutable.getSiblings();
            for (int i = 0, count = siblings.size(); i < count; ++i) {
                final Component part = siblings.get(i);
                out.add(part);
                add(part, out);
            }
            out.add(END);
        }
    }

    /** Behind the last part of a text. */
    private static final Object END = new Object();

    private static boolean consistsOf(final Object text, final Object[] parts) {
        if (!(text instanceof final ItemLore lore)) {
            return next((Component) text, parts, 0) == parts.length;
        }
        final List<Component> lines = lore.lines();
        int at = 0;
        for (int i = 0, count = lines.size(); i < count; ++i) {
            final Component line = lines.get(i);
            if (at == parts.length || parts[at] != line || (at = next(line, parts, at + 1)) < 0) {
                return false;
            }
        }
        return at == parts.length;
    }

    /** Where the parts of this text end, or -1 if it has others. */
    private static int next(final Component text, final Object[] parts, int at) {
        if (!(text instanceof final MutableComponent mutable)) {
            return at;
        }
        if (at == parts.length || parts[at++] != mutable.getStyle()) {
            return -1;
        }
        final List<Component> siblings = mutable.getSiblings();
        for (int i = 0, count = siblings.size(); i < count; ++i) {
            final Component part = siblings.get(i);
            if (at == parts.length || parts[at] != part || (at = next(part, parts, at + 1)) < 0) {
                return -1;
            }
        }
        return at == parts.length || parts[at] != END ? -1 : at + 1;
    }
}
