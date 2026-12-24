package weft.skript.code.ch.njol.skript.aliases;

import java.util.ArrayList;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.SkriptPatches;
import weft.text.ItemText;

public class ItemType {

    ArrayList<ItemData> types;
    private ItemMeta globalMeta;

    public native ItemMeta getItemMeta();

    private native String weft$name();

    /** The item whose meta {@link #getItemMeta} copies. Null if there is none, or a meta of its own. */
    @Add
    public ItemStack weft$stack() {
        return this.globalMeta != null ? null : this.types.get(0).getStack();
    }

    public native int getAmount();

    private native ItemStack weft$getRandom();

    /** Nearly every item type has one kind of item. */
    @Replace
    public ItemStack getRandom() {
        if (this.types.size() != 1 || !SkriptPatches.ITEMS_READ.on()) {
            return this.weft$getRandom();
        }
        final ItemStack stack = this.types.get(0).getStack();
        if (stack == null) {
            return null;
        }
        final ItemStack copy = stack.clone();
        copy.setAmount(this.getAmount());
        return copy;
    }

    @Replace
    public String name() {
        final ItemStack stack = SkriptPatches.ITEMS_READ.on() ? this.weft$stack() : null;
        return stack == null ? this.weft$name() : ItemText.name(stack);
    }
}
