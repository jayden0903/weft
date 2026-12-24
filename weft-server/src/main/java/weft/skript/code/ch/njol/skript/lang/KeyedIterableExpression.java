package weft.skript.code.ch.njol.skript.lang;

import java.util.Iterator;
import org.bukkit.event.Event;

public interface KeyedIterableExpression<T> extends Expression<T> {

    Iterator<KeyedValue<T>> keyedIterator(Event event);
}
