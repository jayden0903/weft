package weft.skript.code.ch.njol.skript.lang;

import java.util.Iterator;
import java.util.stream.Stream;
import org.bukkit.event.Event;
import weft.skript.code.ch.njol.skript.classes.Changer.ChangeMode;

public interface Expression<T> {

    T getSingle(Event event);

    T[] getArray(Event event);

    T[] getAll(Event event);

    Iterator<? extends T> iterator(Event event);

    Stream<? extends T> stream(Event event);

    Class<?>[] acceptChange(ChangeMode mode);

    void change(Event event, Object[] delta, ChangeMode mode);
}
