package weft.skript.code.ch.njol.skript.expressions;

import org.bukkit.Material;
import org.bukkit.event.Event;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import weft.compat.ClassTemplate.Replace;
import weft.skript.SkriptPatches;
import weft.skript.code.ch.njol.skript.aliases.ItemType;
import weft.skript.code.ch.njol.skript.lang.Expression;
import weft.text.ItemText;

public class ExprLore {

    private Expression<Number> lineNumber;
    private Expression<?> item;

    private native String[] weft$get(Event event);

    @Replace
    protected String[] get(final Event event) {
        if (!SkriptPatches.ITEMS_READ.on()) {
            return this.weft$get(event);
        }
        final Object item = this.item.getSingle(event);
        final Number number = this.lineNumber != null ? this.lineNumber.getSingle(event) : null;
        if (number == null && this.lineNumber != null) {
            return null;
        }
        if (item == null || item instanceof final ItemStack stack && stack.getType() == Material.AIR) {
            return new String[0];
        }
        final ItemStack stack = item instanceof final ItemStack own ? own : ((ItemType) item).weft$stack();
        final String[] lore;
        if (stack != null) {
            lore = ItemText.lore(stack);
        } else {
            final ItemMeta meta = ((ItemType) item).getItemMeta();
            lore = meta == null || !meta.hasLore() ? new String[0] : meta.getLore().toArray(new String[0]);
        }
        if (number == null) {
            return lore;
        }
        final int line = number.intValue() - 1;
        return line < 0 || line >= lore.length ? new String[0] : new String[]{lore[line]};
    }
}
