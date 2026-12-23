package weft.skript;

import org.bukkit.event.Event;

/** Whether an expression brings its own stream(Event) instead of the one that goes through its iterator. */
public final class OwnStream extends ClassValue<Boolean> {

    @Override
    protected Boolean computeValue(final Class<?> type) {
        try {
            return !type.getMethod("stream", Event.class).getDeclaringClass().getName().equals("ch.njol.skript.lang.Expression");
        } catch (final NoSuchMethodException e) {
            return true;
        }
    }
}
