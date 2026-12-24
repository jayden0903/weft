package weft.skript.code.org.skriptlang.skript.lang.properties;

import java.lang.reflect.Array;
import java.util.AbstractMap.SimpleEntry;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.bukkit.event.Event;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.OwnStream;
import weft.skript.SkriptPatches;
import weft.skript.code.ch.njol.skript.lang.Expression;
import weft.skript.code.org.skriptlang.skript.lang.properties.handlers.base.ExpressionPropertyHandler;

public abstract class PropertyBaseExpression<H extends ExpressionPropertyHandler<?, ?>> {

    /** Expressions that bring a stream of their own are asked for that. */
    @Add
    private static final OwnStream weft$ownStream = new OwnStream();

    protected Expression<?> expr;
    protected PropertyMap<H> properties;

    protected native <T> Object convert(Event event, H handler, T source);

    public abstract Class<?> getReturnType();

    private native Object[] weft$get(Event event);

    /** The class of the last source and its handler. A place in a script sees the same class nearly always. */
    @Add
    private volatile SimpleEntry<Class<?>, H> weft$last;

    /** The value for one source, null for none. */
    @Add
    public Object weft$of(final Event event, final Object source) {
        if (source == null) {
            return null;
        }
        final Class<?> type = source.getClass();
        SimpleEntry<Class<?>, H> last = this.weft$last;
        if (last == null || last.getKey() != type) {
            this.weft$last = last = new SimpleEntry<>(type, this.properties.getHandler(type));
        }
        final H handler = last.getValue();
        final Object value = handler == null ? null : this.convert(event, handler, source);
        if (value != null && value.getClass().isArray()) {
            for (final Object part : (Object[]) value) {
                if (part != null) {
                    return part;
                }
            }
            return null;
        }
        return value;
    }

    @Replace
    protected Object[] get(final Event event) {
        final Expression<?> expr = this.expr;
        if (!SkriptPatches.CACHES.on() || weft$ownStream.get(expr.getClass())) {
            return this.weft$get(event);
        }
        final Iterator<?> sources = expr.iterator(event);
        Object first = null;
        List<Object> more = null;
        while (sources != null && sources.hasNext()) {
            final Object source = sources.next();
            final H handler = this.properties.getHandler(source.getClass());
            if (handler == null) {
                continue;
            }
            final Object value = this.convert(event, handler, source);
            if (value == null) {
                continue;
            }
            if (value.getClass().isArray()) {
                for (final Object part : (Object[]) value) {
                    if (part != null) {
                        if (first == null) {
                            first = part;
                        } else {
                            (more == null ? more = new ArrayList<>() : more).add(part);
                        }
                    }
                }
            } else if (first == null) {
                first = value;
            } else {
                (more == null ? more = new ArrayList<>() : more).add(value);
            }
        }
        final Object[] values = (Object[]) Array.newInstance(this.getReturnType(), first == null ? 0 : more == null ? 1 : more.size() + 1);
        if (first != null) {
            values[0] = first;
            for (int i = 1; i < values.length; ++i) {
                values[i] = more.get(i - 1);
            }
        }
        return values;
    }
}
