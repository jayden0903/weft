package weft.skript.code.ch.njol.skript.expressions.base;

import java.util.Map;
import org.bukkit.event.Event;
import weft.compat.ClassTemplate.Add;
import weft.skript.code.org.skriptlang.skript.lang.converter.Converter;

public class EventValueExpression<T> {

    private Map<Class<? extends Event>, Converter<?, ? extends T>> converters;

    private native <E extends Event> T getValue(E event);

    /** The class of the last event and what gives its value. Both in one object, so they always belong together. */
    @Add
    private Map.Entry<Class<?>, Converter<?, ?>> weft$last;

    @Add
    @SuppressWarnings("unchecked")
    public Object weft$value(final Event event) {
        final Map.Entry<Class<?>, Converter<?, ?>> last = this.weft$last;
        if (last != null && last.getKey() == event.getClass()) {
            return ((Converter<Event, Object>) last.getValue()).convert(event);
        }
        final Object value = this.getValue(event);
        final Converter<?, ?> converter = this.converters.get(event.getClass());
        if (converter != null) {
            this.weft$last = Map.entry(event.getClass(), converter);
        }
        return value;
    }
}
