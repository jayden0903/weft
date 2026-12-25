package weft.lane;

import javax.annotation.Nullable;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.bukkit.event.HandlerList;
import weft.Switch;

/**
 * An item that a player picks up, between its listeners and the rest. The server thread runs the listeners and everything between them, as one {@link Steps step}, and what is left is written down here:
 * the item goes into the inventory, out of the world, and everybody sees it fly. That is nine tenths of the work, and the thread whose turn it is does it itself, instead of waiting for it. Nobody comes
 * between: a listener of somebody else that asks for this player or this item has to wait for the end of the turn from the moment on when it goes on, see {@code Team.returned}.
 *
 * <p>Only if nobody listens to what the rest can call. Else the turn would stand there with half of it done, and the server thread does the whole step.</p>
 */
public final class PickUp {

    private static final Switch SWITCH = Switch.of("lane.pickup", true);

    /** Null: the listeners have said no, or it was not done for another reason. */
    @Nullable
    public ItemStack item;
    @Nullable
    public Item type;
    public int count;
    public boolean flies;

    /** Before the call, by the thread whose turn it is. @return null if the server thread has to do everything */
    @Nullable
    public static PickUp ifRestIsQuiet() {
        return SWITCH.on() && isQuiet(org.bukkit.event.entity.EntityRemoveEvent.getHandlerList()) && isQuiet(io.papermc.paper.event.player.PlayerInventorySlotChangeEvent.getHandlerList())
            && isQuiet(org.bukkit.event.player.PlayerStatisticIncrementEvent.getHandlerList()) && isQuiet(com.destroystokyo.paper.event.player.PlayerAdvancementCriterionGrantEvent.getHandlerList())
            && isQuiet(org.bukkit.event.player.PlayerAdvancementDoneEvent.getHandlerList()) && isQuiet(org.bukkit.event.player.PlayerRecipeDiscoverEvent.getHandlerList()) ? new PickUp() : null;
    }

    private static boolean isQuiet(final HandlerList listeners) {
        return listeners.getRegisteredListeners().length == 0;
    }

    public void leave(final ItemStack item, final Item type, final int count, final boolean flies) {
        this.item = item;
        this.type = type;
        this.count = count;
        this.flies = flies;
    }
}
