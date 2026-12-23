package weft.lane;

import java.util.function.BooleanSupplier;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.bukkit.event.HandlerList;

/**
 * Steps that have items in their hands while listeners run: a hopper takes one out, calls the event, and writes afterwards what is left. In Paper only the listeners of this event can come
 * between. With areas a listener for somebody else could, while the thread waits for its turn at the main thread, and empty a chest whose items are then written back. So the main thread does such a
 * step as a whole, from before the event until after it. It costs the area the same one call.
 */
public final class Steps {

    private Steps() {
    }

    /** Whether the main thread has to do it, because somebody listens. In front of the lambda. */
    public static boolean isStep(final HandlerList listeners) {
        return Lane.isCall() && listeners.getRegisteredListeners().length != 0;
    }

    public static boolean isStep(final HandlerList first, final HandlerList second) {
        return Lane.isCall() && (first.getRegisteredListeners().length != 0 || second.getRegisteredListeners().length != 0);
    }

    /**
     * On the main thread.
     *
     * @param step runs unless one of the containers has gone while the area waited
     */
    public static boolean move(final Container from, final Container to, final BooleanSupplier step) {
        return Lane.ask(() -> !isGone(from) && !isGone(to) && step.getAsBoolean());
    }

    /** The same for the item of one slot, which has to be there still. */
    public static boolean move(final Container from, final int slot, final ItemStack item, final Container to, final BooleanSupplier step) {
        return move(from, to, () -> from.getItem(slot) == item && !item.isEmpty() && step.getAsBoolean());
    }

    private static boolean isGone(final Container container) {
        return switch (container) {
            case final BlockEntity block -> block.isRemoved();
            case final Entity entity -> entity.isRemoved();
            case final CompoundContainer both -> isGone(both.container1) || isGone(both.container2);
            default -> false;
        };
    }
}
