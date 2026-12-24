package weft.skript.code.ch.njol.skript.lang;

import org.bukkit.event.Event;

public abstract class TriggerItem {

    public static native boolean walk(TriggerItem start, Event event);
}
