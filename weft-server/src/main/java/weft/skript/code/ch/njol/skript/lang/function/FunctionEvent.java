package weft.skript.code.ch.njol.skript.lang.function;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

public final class FunctionEvent<T> extends Event {

    public FunctionEvent(final Function<? extends T> function) {
    }

    @Override
    public native HandlerList getHandlers();
}
