package weft.skript.code.org.skriptlang.skript.bukkit.base.types;

import org.bukkit.inventory.ItemStack;
import weft.compat.ClassTemplate.Replace;
import weft.skript.SkriptPatches;
import weft.skript.code.ch.njol.skript.util.slot.Slot;
import weft.text.ItemText;

public class SlotClassInfo {

    static class SlotNameHandler {

        private native String weft$convert(Slot slot);

        @Replace
        public String convert(final Slot slot) {
            if (!SkriptPatches.ITEMS_READ.on()) {
                return this.weft$convert(slot);
            }
            final ItemStack stack = slot.getItem();
            return stack == null ? null : ItemText.name(stack);
        }
    }
}
