package weft.turn;

import java.util.List;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.HorseInventoryMenu;
import net.minecraft.world.inventory.MerchantContainer;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.trading.Merchant;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.inventory.CraftInventoryCustom;
import org.bukkit.inventory.InventoryHolder;
import weft.entity.ClassInfo;

/**
 * What the turn of a player looks at because he has a menu open: {@code broadcastChanges} reads all slots, and {@code stillValid} asks
 * whether the menu can stay open. For the menus of the server that is a block, a block entity, his own things, or one mob: a villager, a
 * horse, a minecart with a chest.
 */
public final class OpenMenu {

    private OpenMenu() {
    }

    /**
     * Finds the entities that belong to the menu.
     *
     * @return false if a class of a plugin is part of it, so that nobody knows what it looks at
     */
    public static boolean findEntities(final AbstractContainerMenu menu, final List<Entity> into) {
        if (!ClassInfo.isVanilla(menu.getClass())) {
            return false;
        }
        if (menu instanceof final HorseInventoryMenu ofHorse) {
            into.add(ofHorse.horse);
        }
        if (menu instanceof final MerchantMenu trade && !addMerchant(trade.weft$trader(), into)) {
            return false;
        }
        Container last = null;
        for (final Slot slot : menu.slots) {
            if (!ClassInfo.isVanilla(slot.getClass()) || slot.container != last && !add(last = slot.container, into)) {
                return false;
            }
        }
        return true;
    }

    private static boolean add(final Container container, final List<Entity> into) {
        if (container instanceof final Entity entity) {
            into.add(entity);
            return entity.weft$classInfo.serverClass();
        }
        if (container instanceof final CompoundContainer both) {
            return add(both.container1, into) && add(both.container2, into);
        }
        if (container instanceof final MerchantContainer trade) {
            return ClassInfo.isVanilla(trade.getClass()) && addMerchant(trade.weft$merchant(), into);
        }
        if (!ClassInfo.isVanilla(container.getClass())) {
            return false;
        }
        // the others would make a copy of their block to answer
        return !(container instanceof SimpleContainer || CraftInventoryCustom.weft$isCustom(container)) || addHolder(container.getOwner(), into);
    }

    private static boolean addMerchant(final Merchant merchant, final List<Entity> into) {
        if (merchant instanceof final Entity entity) {
            into.add(entity);
        }
        return ClassInfo.isVanilla(merchant.getClass());
    }

    private static boolean addHolder(final InventoryHolder holder, final List<Entity> into) {
        if (holder instanceof final CraftEntity entity) {
            into.add(entity.getHandle());
        }
        return holder == null || ClassInfo.isVanilla(holder.getClass());
    }
}
