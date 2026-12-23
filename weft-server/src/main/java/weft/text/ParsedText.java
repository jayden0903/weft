package weft.text;

import com.mojang.serialization.DynamicOps;
import io.papermc.paper.adventure.AdventureComponent;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.List;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.PlainTextContents;
import org.jspecify.annotations.Nullable;

/** What comes back when a text is written as JSON and read again. Most texts come back as they were, those are not written at all. */
final class ParsedText {

    private static final int MAX_DEPTH = 16;
    private static final VarHandle BOLD = flag("bold");
    private static final VarHandle ITALIC = flag("italic");
    private static final VarHandle UNDERLINED = flag("underlined");
    private static final VarHandle STRIKETHROUGH = flag("strikethrough");
    private static final VarHandle OBFUSCATED = flag("obfuscated");

    private ParsedText() {
    }

    private static VarHandle flag(final String name) {
        try {
            return MethodHandles.privateLookupIn(Style.class, MethodHandles.lookup()).findVarHandle(Style.class, name, Boolean.class);
        } catch (final ReflectiveOperationException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    /** Null if the text cannot be written or read. */
    static @Nullable Component of(final Component text, final HolderLookup.Provider registries) {
        final Component known = known(text);
        if (known != null) {
            return known;
        }
        final DynamicOps<Tag> ops = registries.createSerializationContext(NbtOps.INSTANCE);
        return ComponentSerialization.FLAT_CODEC.encodeStart(ops, text).flatMap(json -> ComponentSerialization.FLAT_CODEC.parse(ops, json)).result().orElse(null);
    }

    /** Null if it takes the way through JSON to know. */
    static @Nullable Component known(final Component text) {
        final Component vanilla = text instanceof final AdventureComponent wrapped ? wrapped.deepConverted() : text;
        return comesBackEqual(vanilla, 0) ? vanilla : null;
    }

    private static boolean comesBackEqual(final Component text, final int depth) {
        if (text.getClass() != MutableComponent.class || depth > MAX_DEPTH || !(text.getContents() instanceof final PlainTextContents contents)
            || contents != PlainTextContents.EMPTY && contents.text().isEmpty() || !comesBackEqual(text.getStyle())) {
            return false;
        }
        final List<Component> siblings = text.getSiblings();
        for (int i = 0, size = siblings.size(); i < size; ++i) {
            if (!comesBackEqual(siblings.get(i), depth + 1)) {
                return false;
            }
        }
        return true;
    }

    private static boolean comesBackEqual(final Style style) {
        if (style == Style.EMPTY) {
            return true;
        }
        final Boolean bold = (Boolean) BOLD.get(style);
        final Boolean italic = (Boolean) ITALIC.get(style);
        final Boolean underlined = (Boolean) UNDERLINED.get(style);
        final Boolean strikethrough = (Boolean) STRIKETHROUGH.get(style);
        final Boolean obfuscated = (Boolean) OBFUSCATED.get(style);
        if (!isConstant(bold) || !isConstant(italic) || !isConstant(underlined) || !isConstant(strikethrough) || !isConstant(obfuscated) || style.getHoverEvent() != null) {
            return false;
        }
        final ClickEvent click = style.getClickEvent();
        if (click != null) {
            return click.getClass() == ClickEvent.class && click.getAction().isAllowedFromServer();
        }
        // a style without anything comes back as the empty one
        return style.getColor() != null || bold != null || italic != null || underlined != null || strikethrough != null || obfuscated != null
            || style.getShadowColor() != null || style.getInsertion() != null;
    }

    /** {@link Style} compares them by identity. */
    private static boolean isConstant(final Boolean value) {
        return value == null || value == Boolean.TRUE || value == Boolean.FALSE;
    }
}
