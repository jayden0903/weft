package weft.skript.code.ch.njol.skript;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import weft.Verify;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.Listed;
import weft.skript.PerClass;
import weft.skript.SkriptPatches;
import weft.skript.code.ch.njol.skript.lang.SkriptEvent;
import weft.skript.code.ch.njol.skript.lang.Trigger;
import weft.skript.code.ch.njol.skript.timings.SkriptTimings;
import weft.skript.code.ch.njol.skript.variables.Variables;
import weft.skript.compile.Code;
import weft.skript.compile.Still;
import weft.skript.compile.Together;

public final class SkriptEventHandler {

    /** The triggers of an event class. */
    @Add
    private static final PerClass weft$triggers = new PerClass();
    /** Goes up after a trigger was added or removed. */
    @Add
    private static final AtomicInteger weft$changes = new AtomicInteger();

    private static native void weft$check(Event event, EventPriority priority);

    private static native boolean isCancelled(Event event);

    private static native List<Trigger> weft$getTriggers(Class<? extends Event> event);

    private static native void weft$registerBukkitEvent(Trigger trigger, Class<? extends Event> event);

    private static native void weft$unregisterBukkitEvents(Trigger trigger);

    /** What Skript does on the server thread, without an object and a look at the clock for each trigger. */
    @Replace
    private static void check(final Event event, final EventPriority priority) {
        if (!SkriptPatches.DISPATCH.on() || !Code.isMain() || !Bukkit.isPrimaryThread() || Skript.logVeryHigh()) {
            weft$check(event, priority);
            return;
        }
        final Listed listed = weft$listed(event.getClass());
        final List<?> triggers = listed.list();
        final int count = triggers.size();
        if (count == 0) {
            return;
        }
        final boolean cancelled = isCancelled(event);
        // an addon may have put local variables there, which could make a difference
        final Together still = listed.still() != null && count <= Long.SIZE && SkriptPatches.STILL.on() && !Skript.debug() && !Variables.weft$hasLocals(event) ? listed.still() : null;
        long nothing = still == null ? 0L : still.nothing(event);
        final boolean together = nothing != 0L;
        long asked = 0L;
        boolean ran = false;
        for (int i = 0; i < count; ++i) {
            final Trigger trigger = (Trigger) triggers.get(i);
            final SkriptEvent of = trigger.getEvent();
            if (of.getEventPriority() != priority || !of.getListeningBehavior().matches(cancelled)) {
                continue;
            }
            final long bit = 1L << i;
            if (nothing != 0L && ran && ((nothing & bit) != 0L || !SkriptPatches.STILL_JOIN.on())) {
                // the trigger before may have changed something
                nothing = still.nothing(event);
                ran = false;
            }
            if ((nothing & bit) != 0L && still.leaves(i)) {
                continue;
            }
            if (!of.check(event)) {
                if (Weft.VERIFY) {
                    Still.over(); // it does not run at all
                }
                continue;
            }
            if (still != null && still.still(i) != null && (nothing & bit) == 0L) {
                if (still.still(i).nothing(event)) {
                    asked |= bit;
                    continue;
                }
                if (Weft.VERIFY && Still.isAsked()) { // it runs, and must not do anything
                    asked |= bit;
                }
            }
            ran = true;
            if (of.canExecuteAsynchronously()) {
                weft$run(trigger, event);
            } else {
                try {
                    weft$run(trigger, event);
                } catch (final Exception e) {
                    Skript.exception(e);
                }
            }
        }
        if (asked != 0L) {
            if (!together) {
                still.join(event, asked);
            } else if (nothing != 0L && SkriptPatches.STILL_JOIN.on()) {
                still.add(event, asked);
            }
        }
    }

    @Add
    private static void weft$run(final Trigger trigger, final Event event) {
        final Object timing = SkriptTimings.enabled() ? SkriptTimings.start(trigger.getDebugLabel()) : null;
        trigger.execute(event);
        SkriptTimings.stop(timing);
        if (Weft.VERIFY) {
            Still.over();
        }
    }

    /** Only for the loop of check(), which does not change the list. */
    @Replace
    @SuppressWarnings("unchecked")
    private static List<Trigger> getTriggers(final Class<? extends Event> event) {
        if (!SkriptPatches.CACHES.on()) {
            return weft$getTriggers(event);
        }
        return (List<Trigger>) weft$listed(event).list();
    }

    @Add
    private static Listed weft$listed(final Class<? extends Event> event) {
        final PerClass.Slot slot = weft$triggers.get(event);
        final int changes = weft$changes.get() + Still.made();
        Listed known = (Listed) slot.value;
        if (known == null || known.changes() != changes) {
            final List<Trigger> triggers = weft$getTriggers(event);
            known = new Listed(triggers, changes, Still.of(triggers));
            slot.publish(known);
        } else if (Weft.VERIFY) {
            final Listed listed = known;
            Verify.check("skript.cache", changes != weft$changes.get() + Still.made() || known.list().equals(weft$getTriggers(event)), () -> "triggers of " + event + ", " + listed.list().size());
        }
        return known;
    }

    @Replace
    public static void registerBukkitEvent(final Trigger trigger, final Class<? extends Event> event) {
        try {
            weft$registerBukkitEvent(trigger, event);
        } finally {
            Still.forget();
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
            Still.forget();
            weft$changes.incrementAndGet();
            // else the lists of events that do not come any more keep the triggers of old scripts
            weft$triggers.forget();
        }
    }
}
