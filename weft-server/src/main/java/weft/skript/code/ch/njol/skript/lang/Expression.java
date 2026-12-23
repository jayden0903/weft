package weft.skript.code.ch.njol.skript.lang;

import java.util.Iterator;
import java.util.stream.Stream;
import org.bukkit.event.Event;

public interface Expression<T> {

    T[] getArray(Event event);

    Iterator<? extends T> iterator(Event event);

    Stream<? extends T> stream(Event event);
}
