package weft.text;

import io.papermc.paper.adventure.AdventureComponent;
import io.papermc.paper.adventure.PaperAdventure;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.annotation.Nullable;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslationArgument;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import weft.Switch;
import weft.Verify;

/**
 * Text of the server as text for plugins: the message of a death, of somebody who joins, the name of something. Paper lets one codec take it apart into maps
 * and another one put it together again. Here it is translated directly, if it consists of the usual things.
 */
public final class ServerText {

    public static final Switch SWITCH = Switch.of("servertext", true);

    private static final int MAX_DEPTH = 16;
    private static final int MAX_COUNT = 99; // the codec refuses more
    /** What the usual items of players have. None of it can be changed. */
    private static final Set<DataComponentType<?>> COMPONENTS = new ReferenceOpenHashSet<>(List.of(
        DataComponents.CUSTOM_NAME, DataComponents.LORE, DataComponents.ENCHANTMENTS, DataComponents.DAMAGE, DataComponents.MAX_DAMAGE, DataComponents.UNBREAKABLE,
        DataComponents.CUSTOM_MODEL_DATA, DataComponents.REPAIR_COST, DataComponents.ATTRIBUTE_MODIFIERS, DataComponents.DYED_COLOR, DataComponents.HIDE_ADDITIONAL_TOOLTIP
    ));

    private ServerText() {
    }

    /** What Paper's serializer returns, or null if that has to be asked. */
    @Nullable
    public static Component toAdventure(final net.minecraft.network.chat.Component text) {
        return SWITCH.on() ? translate(text, 0) : null;
    }

    /** Verify mode. */
    public static void verify(final Component paper, final Component text) {
        Verify.check("servertext", SameText.same(paper, text), () -> paper + " but " + text);
    }

    @Nullable
    private static Component translate(final net.minecraft.network.chat.Component text, final int depth) {
        if (depth > MAX_DEPTH) {
            return null;
        }
        if (text instanceof final AdventureComponent wrapper) {
            return WrappedText.isPlain(wrapper.adventure$component()) ? wrapper.adventure$component() : null;
        }
        if (text.getClass() != MutableComponent.class) {
            return null;
        }
        Component result;
        if (text.getContents() instanceof final PlainTextContents plain) {
            result = Component.text(plain.text());
        } else if (text.getContents() instanceof final TranslatableContents contents) {
            result = translate(contents, depth);
            if (result == null) {
                return null;
            }
        } else {
            return null;
        }
        if (!text.getStyle().isEmpty()) {
            final Style style = translate(text.getStyle(), depth);
            if (style == null) {
                return null;
            }
            result = result.style(style);
        }
        final List<net.minecraft.network.chat.Component> siblings = text.getSiblings();
        if (siblings.isEmpty()) {
            return result;
        }
        final List<Component> children = new ArrayList<>(siblings.size());
        for (int i = 0, size = siblings.size(); i < size; ++i) {
            final Component child = translate(siblings.get(i), depth + 1);
            if (child == null) {
                return null;
            }
            children.add(child);
        }
        return result.children(children);
    }

    private static Component translate(final TranslatableContents contents, final int depth) {
        final Object[] args = contents.getArgs();
        final List<TranslationArgument> arguments = args.length == 0 ? Collections.emptyList() : new ArrayList<>(args.length);
        for (final Object arg : args) {
            if (arg instanceof final String string) {
                arguments.add(TranslationArgument.component(Component.text(string)));
            } else if (arg instanceof final Integer number) {
                arguments.add(TranslationArgument.numeric(number));
            } else {
                final Component component = arg instanceof final net.minecraft.network.chat.Component text ? translate(text, depth + 1) : null;
                if (component == null) {
                    return null;
                }
                arguments.add(TranslationArgument.component(component));
            }
        }
        return Component.translatable(contents.getKey(), arguments).fallback(contents.getFallback());
    }

    private static Style translate(final net.minecraft.network.chat.Style style, final int depth) {
        if (style.getShadowColor() != null) {
            return null;
        }
        final Style.Builder result = Style.style();
        final net.minecraft.network.chat.TextColor colour = style.getColor();
        if (colour != null) {
            final TextColor translated = translate(colour);
            if (translated == null) {
                return null;
            }
            result.color(translated);
        }
        decorate(result, TextDecoration.BOLD, style.bold);
        decorate(result, TextDecoration.ITALIC, style.italic);
        decorate(result, TextDecoration.UNDERLINED, style.underlined);
        decorate(result, TextDecoration.STRIKETHROUGH, style.strikethrough);
        decorate(result, TextDecoration.OBFUSCATED, style.obfuscated);
        final net.minecraft.network.chat.ClickEvent click = style.getClickEvent();
        if (click != null) {
            final ClickEvent.Action action = click.getAction().isAllowedFromServer() ? ClickEvent.Action.NAMES.value(click.getAction().getSerializedName()) : null;
            if (action == null) {
                return null;
            }
            result.clickEvent(ClickEvent.clickEvent(action, click.getValue()));
        }
        if (style.getHoverEvent() != null) {
            final HoverEvent<?> hover = translate(style.getHoverEvent(), depth);
            if (hover == null) {
                return null;
            }
            result.hoverEvent(hover);
        }
        if (style.getInsertion() != null) {
            result.insertion(style.getInsertion());
        }
        if (style.font != null) {
            result.font(PaperAdventure.asAdventure(style.font));
        }
        return result.build();
    }

    private static void decorate(final Style.Builder style, final TextDecoration decoration, @Nullable final Boolean state) {
        if (state != null) {
            style.decoration(decoration, state.booleanValue());
        }
    }

    @Nullable
    private static TextColor translate(final net.minecraft.network.chat.TextColor colour) {
        if (colour.name != null) {
            return NamedTextColor.NAMES.value(colour.name);
        }
        return colour.getValue() >>> 24 == 0 ? TextColor.color(colour.getValue()) : null;
    }

    private static HoverEvent<?> translate(final net.minecraft.network.chat.HoverEvent hover, final int depth) {
        final net.minecraft.network.chat.Component text = hover.getValue(net.minecraft.network.chat.HoverEvent.Action.SHOW_TEXT);
        if (text != null) {
            final Component shown = translate(text, depth + 1);
            return shown == null ? null : HoverEvent.showText(shown);
        }
        final net.minecraft.network.chat.HoverEvent.EntityTooltipInfo entity = hover.getValue(net.minecraft.network.chat.HoverEvent.Action.SHOW_ENTITY);
        if (entity != null) {
            final Component name = entity.name.isEmpty() ? null : translate(entity.name.get(), depth + 1);
            return name == null && entity.name.isPresent() ? null
                : HoverEvent.showEntity(HoverEvent.ShowEntity.showEntity(PaperAdventure.asAdventure(BuiltInRegistries.ENTITY_TYPE.getKey(entity.type)), entity.id, name));
        }
        final net.minecraft.network.chat.HoverEvent.ItemStackInfo item = hover.getValue(net.minecraft.network.chat.HoverEvent.Action.SHOW_ITEM);
        if (item == null) {
            return null;
        }
        final ItemStack stack = item.getItemStack();
        final DataComponentPatch components = stack.getComponentsPatch();
        return stack.isEmpty() || item.count > MAX_COUNT || !isUsual(components) ? null
            : HoverEvent.showItem(HoverEvent.ShowItem.showItem(PaperAdventure.asAdventure(BuiltInRegistries.ITEM.getKey(stack.getItem())), item.count, PaperAdventure.asAdventure(components)));
    }

    /** Whether everything that the item has can be handed on as it is. The codec makes a copy, which only matters for what can be changed. */
    private static boolean isUsual(final DataComponentPatch components) {
        for (final Map.Entry<DataComponentType<?>, Optional<?>> component : components.entrySet()) {
            if (!COMPONENTS.contains(component.getKey())) {
                return false;
            }
            final Object value = component.getValue().orElse(null);
            if (value instanceof AdventureComponent || value instanceof final ItemLore lore && !isOfServer(lore.lines())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isOfServer(final List<net.minecraft.network.chat.Component> texts) {
        for (int i = 0, size = texts.size(); i < size; ++i) {
            if (texts.get(i) instanceof AdventureComponent) {
                return false;
            }
        }
        return true;
    }
}
