package weft.lane;

import io.papermc.paper.inventory.PaperInventoryCustomHolderContainer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.bukkit.craftbukkit.entity.CraftEntity;
import weft.area.Areas;
import weft.area.Here;

/**
 * Menus that show something of another area: the inventory of a player far away ({@code /invsee}), a chest that a plugin has opened from somewhere else. What the player's own turn does with
 * such a menu, telling him what has changed and closing it, is a lane turn with both areas at rest. So no item is seen between two places. Clicks come between ticks, when everything rests.
 *
 * <p>An inventory that a plugin has made belongs to nobody. Only listeners write it, and they have all who look at it at rest, see {@link Api#container}.</p>
 */
public final class Menus {

    private static final Container[] NONE = new Container[0];

    private Menus() {
    }

    /** The part of a player's turn that looks after his open menu. */
    public static void tick(final ServerPlayer player, final Runnable tick) {
        if (!Areas.isAsking() || player.containerMenu == player.inventoryMenu && !player.containerMenu.weft$ofPlugin) {
            tick.run();
            return;
        }
        final Container[] containers = containers(player.containerMenu, player);
        boolean away = player.containerMenu.weft$ofPlugin || !Here.now().ofAreaThread; // the main thread runs areas of its own as well, and only has to ask for the others
        for (int i = 0; i < containers.length && !away; ++i) {
            away = isAway(containers[i]);
        }
        if (away) {
            if (Here.onAreaThread()) {
                LaneStats.menu();
            }
            Lane.call(() -> {
                for (final Container container : containers) {
                    Api.container(container);
                }
                tick.run();
            });
        } else {
            tick.run();
        }
    }

    /** Whether the open menu may stay open. If a plugin has made it or a slot of it, the plugin is asked on the main thread. */
    public static boolean isValid(final Player player) {
        final AbstractContainerMenu menu = player.containerMenu;
        return menu.weft$ofPlugin && Lane.isCall() ? Lane.ask(() -> menu.stillValid(player)) : menu.stillValid(player);
    }

    /** What the menu shows besides the player's own things. */
    private static Container[] containers(final AbstractContainerMenu menu, final ServerPlayer player) {
        Container[] containers = menu.weft$containers;
        if (containers == null) {
            final List<Container> found = new ArrayList<>(2);
            for (final Slot slot : menu.slots) {
                if (slot.container != player.getInventory() && !found.contains(slot.container)) {
                    found.add(slot.container);
                }
            }
            menu.weft$containers = containers = found.toArray(NONE);
        }
        return containers;
    }

    private static boolean isAway(final Container container) {
        return switch (container) {
            case final Inventory inventory -> Lane.isForeign(inventory.player);
            case final BlockEntity block -> block.getLevel() != null && Lane.isForeign(block.getLevel(), block.getBlockPos().getX(), block.getBlockPos().getZ())
                || PluginTurns.isOfPlugin(block);
            case final Entity entity -> Lane.isForeign(entity);
            case final CompoundContainer both -> isAway(both.container1) || isAway(both.container2);
            case final PaperInventoryCustomHolderContainer holder -> isAway(holder.weft$delegate());
            case final net.minecraft.world.inventory.PlayerEnderChestContainer chest -> chest.getOwner() instanceof final CraftEntity owner && Lane.isForeign(owner.getHandleRaw());
            case final net.minecraft.world.inventory.MerchantContainer trade -> trade.weft$merchant() instanceof final Entity trader && Lane.isForeign(trader);
            default -> PluginTurns.isOfPlugin(container);
        };
    }
}
