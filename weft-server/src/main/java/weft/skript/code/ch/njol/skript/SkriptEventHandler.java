package weft.skript.code.ch.njol.skript;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.event.Event;
import weft.Verify;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.Listed;
import weft.skript.PerClass;
import weft.skript.SkriptPatches;
import weft.skript.code.ch.njol.skript.lang.Trigger;

public final class SkriptEventHandler {

    /** The triggers of an event class. */
    @Add
    private static final PerClass weft$triggers = new PerClass();
    /** Goes up after a trigger was added or removed. */
    @Add
    private static final AtomicInteger weft$changes = new AtomicInteger();

    private static native List<Trigger> weft$getTriggers(Class<? extends Event> event);

    private static native void weft$registerBukkitEvent(Trigger trigger, Class<? extends Event> event);

    private static native void weft$unregisterBukkitEvents(Trigger trigger);

    /** Only for the loop of check(), which does not change the list. */
    @Replace
    @SuppressWarnings("unchecked")
    private static List<Trigger> getTriggers(final Class<? extends Event> event) {
        if (!SkriptPatches.CACHES.on()) {
            return weft$getTriggers(event);
        }
        final PerClass.Slot slot = weft$triggers.get(event);
        final int changes = weft$changes.get();
        Listed known = (Listed) slot.value;
        if (known == null || known.changes() != changes) {
            known = new Listed(weft$getTriggers(event), changes);
            slot.publish(known);
        } else if (Weft.VERIFY) {
            final Listed listed = known;
            Verify.check("skript.cache", changes != weft$changes.get() || known.list().equals(weft$getTriggers(event)), () -> "triggers of " + event + ", " + listed.list().size());
        }
        return (List<Trigger>) known.list();
    }

    @Replace
    public static void registerBukkitEvent(final Trigger trigger, final Class<? extends Event> event) {
        try {
            weft$registerBukkitEvent(trigger, event);
        } finally {
            weft$changes.incrementAndGet();
            // else the lists of events that do not come any more keep the triggers of old scripts
            weft$triggers.forget();
        }
    }

    @Replace
    public static void unregisterBukkitEvents(final Trigger trigger) {
        try {
            weft$unregisterBukkitEvents(trigger);
        } finally {
            weft$changes.incrementAndGet();
            // else the lists of events that do not come any more keep the triggers of old scripts
            weft$triggers.forget();
        }
    }
}
