package weft.world;

import javax.annotation.Nullable;
import net.minecraft.world.Container;
import org.bukkit.craftbukkit.inventory.CraftInventory;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.inventory.HopperInventorySearchEvent;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * Events that Paper builds and calls thousands of times per tick, also when nobody listens. Without listeners they change
 * nothing. The list of listeners is read at every call: a listener that is registered in the middle of a tick gets the
 * next event.
 */
public final class SilentEvents {

    private static final Switch HOPPER_SEARCH = Switch.of("hopperSearchEvent", true);
    private static final Switch PHYSICS = Switch.of("physicsEvent", true);

    private SilentEvents() {
    }

    /** Without listeners the search always gives the container that the hopper found itself. */
    public static boolean skipHopperSearch(@Nullable final Container found) {
        if (!HOPPER_SEARCH.on() || HopperInventorySearchEvent.getHandlerList().getRegisteredListeners().length != 0) {
            return false;
        }
        if (Weft.VERIFY && found != null) {
            Verify.check("hopper_search", new CraftInventory(found).getInventory() == found, () -> "wrapped " + found);
        }
        return true;
    }

    public static boolean skipPhysics() {
        return PHYSICS.on() && BlockPhysicsEvent.getHandlerList().getRegisteredListeners().length == 0;
    }
}
