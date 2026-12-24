package weft.skript.code.ch.njol.skript.lang;

import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;

public abstract class SkriptEvent {

    public enum ListeningBehavior {
        ;

        public native boolean matches(boolean cancelled);
    }

    public native EventPriority getEventPriority();

    public native ListeningBehavior getListeningBehavior();

    public native boolean canExecuteAsynchronously();

    public abstract boolean check(Event event);
}
