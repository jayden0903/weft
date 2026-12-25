package weft.text;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.PlainTextContents;
import org.jspecify.annotations.Nullable;
import weft.Switch;
import weft.Verify;

/**
 * The tag of a text that goes into a packet, made without its codec, which wraps every word and every colour into half a dozen objects on the way. Names above heads, lines above
 * the hotbar and lists of players are mostly words with a colour. Everything else, a text that is translated, that can be clicked or that shows something, is left to the codec.
 *
 * <p>The same things are put into the same maps in the same order, so the bytes are the same too: a map is written in the order of its table, and that depends on what was put
 * into it first.</p>
 */
public final class QuickTag {

    public static final Switch SWITCH = Switch.of("text.quicktag", true);

    private static final int MAX_DEPTH = 64;

    private QuickTag() {
    }

    /** Null if the codec has to do it. */
    public static @Nullable Tag of(final Component text) {
        return SWITCH.on() ? of(text, 0) : null;
    }

    private static @Nullable Tag of(final Component text, final int depth) {
        if (text.getClass() != MutableComponent.class || !(text.getContents() instanceof final PlainTextContents contents) || depth > MAX_DEPTH) {
            return null;
        }
        final Style style = text.getStyle();
        if (style.getClickEvent() != null || style.getHoverEvent() != null) {
            return null;
        }
        final List<Component> parts = text.getSiblings();
        if (parts.isEmpty() && style.isEmpty()) {
            return StringTag.valueOf(contents.text());
        }
        final CompoundTag out = new CompoundTag();
        out.put("text", StringTag.valueOf(contents.text()));
        if (!parts.isEmpty()) {
            final List<Tag> extra = new ArrayList<>(parts.size());
            for (int i = 0, count = parts.size(); i < count; ++i) {
                final Tag part = of(parts.get(i), depth + 1);
                if (part == null) {
                    return null;
                }
                extra.add(part);
            }
            out.put("extra", NbtOps.INSTANCE.mergeToList(NbtOps.INSTANCE.empty(), extra).getOrThrow()); // it wraps words that are among other texts
        }
        // in the order of the codec, which asks for the last fields of a style first
        if (style.getInsertion() != null) {
            out.put("insertion", StringTag.valueOf(style.getInsertion()));
        }
        if (style.font != null) {
            out.put("font", StringTag.valueOf(style.font.toString()));
        }
        put(out, "strikethrough", style.strikethrough);
        put(out, "obfuscated", style.obfuscated);
        put(out, "bold", style.bold);
        put(out, "italic", style.italic);
        put(out, "underlined", style.underlined);
        if (style.getColor() != null) {
            out.put("color", StringTag.valueOf(style.getColor().serialize()));
        }
        if (style.getShadowColor() != null) {
            out.put("shadow_color", IntTag.valueOf(style.getShadowColor()));
        }
        return out;
    }

    private static void put(final CompoundTag out, final String name, final @Nullable Boolean value) {
        if (value != null) {
            out.put(name, ByteTag.valueOf(value));
        }
    }

    /** Verify mode. */
    public static void check(final Tag quick, final Tag tag, final Component text) {
        final ByteBuf first = Unpooled.buffer(), second = Unpooled.buffer();
        final String failed = write(first, quick), expected = write(second, tag);
        Verify.check("text.quicktag", Objects.equals(failed, expected) && (failed != null || first.equals(second)), () -> quick + " is not " + tag + ", " + text);
    }

    private static @Nullable String write(final ByteBuf out, final Tag tag) {
        try {
            FriendlyByteBuf.writeNbt(out, tag);
            return null;
        } catch (final RuntimeException e) {
            return e.toString();
        }
    }
}
