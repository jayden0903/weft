package weft.compat.quiet;

import io.papermc.paper.event.entity.EntityMoveEvent;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.List;
import net.minecraft.world.entity.LivingEntity;
import org.bukkit.Location;
import org.bukkit.plugin.RegisteredListener;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * {@link EntityMoveEvent} for mobs of the server while only listeners are registered that are known to do nothing with them
 * ({@link ReadListeners}): then there is no event, no two locations for it, and an area does not have to rest for the call.
 */
public final class QuietMoves {

    private static final Switch SWITCH = Switch.of("quiet.moves", true);

    /** @param listeners every change makes another array. Weak, so that it does not hold on to a plugin that is gone */
    private record Known(WeakReference<RegisteredListener[]> listeners, boolean read) {
    }

    private static volatile Known known = new Known(new WeakReference<>(null), false);
    static long left; // out since the last report, an update that is lost does not matter

    private QuietMoves() {
    }

    /** Whether nobody would do anything with the event for this move. Any thread that may move the entity. */
    public static boolean nothingToDo(final LivingEntity entity) {
        if (!SWITCH.on()) {
            return false;
        }
        final RegisteredListener[] listeners = EntityMoveEvent.getHandlerList().getRegisteredListeners();
        Known now = known;
        if (!now.listeners.refersTo(listeners)) {
            known = now = new Known(new WeakReference<>(listeners), Arrays.stream(listeners).allMatch(ReadListeners::isMoveListener));
        }
        if (!now.read || !ReadListeners.isServersOwn(entity)) {
            return false;
        }
        ++left;
        if (Weft.VERIFY) {
            verify(entity, listeners);
        }
        return true;
    }

    /** Verify mode: calls them nevertheless. */
    private static void verify(final LivingEntity entity, final RegisteredListener[] listeners) {
        final Location from = new Location(entity.level().getWorld(), entity.xo, entity.yo, entity.zo, entity.yRotO, entity.xRotO);
        final Location to = new Location(entity.level().getWorld(), entity.getX(), entity.getY(), entity.getZ(), entity.getYRot(), entity.getXRot());
        final EntityMoveEvent event = new EntityMoveEvent(entity.getBukkitLivingEntity(), from.clone(), to.clone());
        final boolean passed = event.callEvent();
        Verify.check("quiet.moves", passed && from.equals(event.getFrom()) && to.equals(event.getTo()) && to.getX() == entity.getX() && to.getY() == entity.getY() && to.getZ() == entity.getZ(),
            () -> "the move of " + entity + " was changed, one of " + names(listeners));
    }

    static List<String> names(final RegisteredListener[] listeners) {
        return Arrays.stream(listeners).map(QuietReport::name).distinct().toList();
    }

    static List<String> unread(final RegisteredListener[] listeners) {
        return Arrays.stream(listeners).filter(listener -> !ReadListeners.isMoveListener(listener)).map(QuietReport::name).distinct().toList();
    }
}
