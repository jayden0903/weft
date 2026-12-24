package weft.net;

import io.netty.buffer.ByteBuf;
import io.netty.util.concurrent.FastThreadLocal;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import javax.annotation.Nullable;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.KeybindComponent;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.VirtualComponent;
import net.kyori.adventure.text.event.HoverEvent;
import weft.Switch;
import weft.Verify;
import weft.entity.ClassInfo;

/**
 * The bytes of the texts that were sent last. A message, a title or a line above the hotbar for all players is one object
 * in a packet for each of them, and every packet turned it into tags and the tags into bytes again. Here every network
 * thread does that once.
 *
 * <p>Only for texts that are the same in every language and that can not change: nothing to be translated, nothing that is
 * asked when the text is written, no item.</p>
 */
public final class TextBytes {

    public static final Switch SWITCH = Switch.of("sharedtext", true);

    private static final int SIZE = 64; // a power of two
    private static final int MAX_BYTES = 1 << 14;

    /** The text is not kept alive. */
    private record Entry(WeakReference<Component> text, byte[] bytes) {
    }

    private static final FastThreadLocal<Entry[]> ENTRIES = new FastThreadLocal<>() {
        @Override
        protected Entry[] initialValue() {
            return new Entry[SIZE];
        }
    };

    private TextBytes() {
    }

    /** What this thread has written for the same object, or null. */
    @Nullable
    public static byte[] get(final Component text) {
        final Entry entry = ENTRIES.get()[System.identityHashCode(text) & SIZE - 1];
        return entry != null && entry.text.refersTo(text) ? entry.bytes : null;
    }

    /** The bytes from {@code start} on were just written for the text. */
    public static void put(final Component text, final ByteBuf buffer, final int start) {
        final int length = buffer.writerIndex() - start;
        if (length <= MAX_BYTES && isFixed(text)) {
            final byte[] bytes = new byte[length];
            buffer.getBytes(start, bytes);
            ENTRIES.get()[System.identityHashCode(text) & SIZE - 1] = new Entry(new WeakReference<>(text), bytes);
        }
    }

    /** Verify mode: the original has written the text again. */
    public static void verify(final Component text, final byte[] bytes, final ByteBuf buffer, final int start) {
        final byte[] expected = new byte[buffer.writerIndex() - start];
        buffer.getBytes(start, expected);
        Verify.check("sharedtext", Arrays.equals(bytes, expected), text::toString);
    }

    /** Whether the text is written in the same way for everybody. */
    static boolean isFixed(final net.minecraft.network.chat.Component text) {
        if (text instanceof final io.papermc.paper.adventure.AdventureComponent wrapper) {
            return isFixed(wrapper.adventure$component());
        }
        if (text.getClass() != net.minecraft.network.chat.MutableComponent.class || !(text.getContents() instanceof net.minecraft.network.chat.contents.PlainTextContents)
            || text.getStyle().getHoverEvent() != null) {
            return false;
        }
        for (final net.minecraft.network.chat.Component part : text.getSiblings()) {
            if (!isFixed(part)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isFixed(final Component text) {
        if (!(text instanceof TextComponent || text instanceof KeybindComponent) || text instanceof VirtualComponent || !ClassInfo.isVanilla(text.getClass())) {
            return false;
        }
        final HoverEvent<?> hover = text.hoverEvent();
        if (hover != null) {
            final Object value = hover.value();
            if (value instanceof final HoverEvent.ShowEntity entity) {
                if (entity.name() != null && !isFixed(entity.name())) {
                    return false;
                }
            } else if (!(value instanceof final Component shown) || !isFixed(shown)) {
                return false;
            }
        }
        for (final Component child : text.children()) {
            if (!isFixed(child)) {
                return false;
            }
        }
        return true;
    }
}
