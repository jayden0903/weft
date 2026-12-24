package weft.skript.code.ch.njol.skript.lang;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import weft.Verify;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.Name;
import weft.skript.SkriptPatches;
import weft.skript.code.ch.njol.skript.variables.Variables;
import weft.skript.code.org.skriptlang.skript.lang.script.Script;

public class Variable<T> {

    private Script script;
    private VariableString name;
    private boolean local;
    private boolean list;
    private Class<? extends T>[] types;

    public native boolean returnsNestedStructures();

    public native Iterator<KeyedValue<T>> keyedIterator(Event event);

    public static native <T> T convertIfOldPlayer(String key, boolean local, Event event, T object);

    private native Object weft$getRaw(Event event);

    private native void weft$set(Event event, Object value);

    @Replace
    public Object getRaw(final Event event) {
        final Name name;
        if (!SkriptPatches.NAMES.on() || (name = this.name.weft$name(event, this.script)) == null) {
            return this.weft$getRaw(event);
        }
        if (name.list != this.list) {
            return null;
        }
        final Object value = Variables.weft$get(name, event, this.local);
        if (value instanceof Player && !this.list) {
            return convertIfOldPlayer(name.shown, this.local, event, value);
        }
        if (Weft.VERIFY && !this.list) {
            Verify.check("skript.names", value == Variables.getVariable(name.shown, event, this.local), () -> "value of " + name.shown);
        }
        return value;
    }

    /** {@link #keyedIterator} without a chain of iterators, null if it has to be that one. The values are those of now, whatever happens to the list later. */
    @Add
    @SuppressWarnings("unchecked")
    public Iterator<?> weft$values(final Event event) {
        if (!this.list || this.types.length != 1 || this.types[0] != Object.class || this.returnsNestedStructures()) {
            return null;
        }
        final Name name = this.name.weft$name(event, this.script);
        if (name == null || !name.list || !SkriptPatches.NAMES.on()) {
            return null;
        }
        final Object raw = Variables.weft$get(name, event, this.local);
        if (raw == null) {
            return Collections.emptyIterator();
        }
        final Map<String, Object> entries = (Map<String, Object>) raw;
        final List<Object> values = new ArrayList<>(entries.size());
        for (final Map.Entry<String, Object> entry : entries.entrySet()) {
            final String key = entry.getKey();
            Object value = entry.getValue();
            if (value instanceof final Map<?, ?> below) {
                value = below.get(null);
            }
            if (value instanceof Player) {
                value = convertIfOldPlayer(name.shown.substring(0, name.shown.length() - 1) + key, this.local, event, value);
            }
            if (key != null && value != null) {
                values.add(new KeyedValue<>(key, value));
            }
        }
        if (Weft.VERIFY) {
            final List<Object> own = new ArrayList<>();
            this.keyedIterator(event).forEachRemaining(own::add);
            Verify.check("skript.loop", own.equals(values), () -> name.shown + ": " + values + ", Skript has " + own);
        }
        return values.iterator();
    }

    @Replace
    private void set(final Event event, final Object value) {
        final Name name;
        if (!SkriptPatches.NAMES.on() || (name = this.name.weft$name(event, this.script)) == null) {
            this.weft$set(event, value);
            return;
        }
        Variables.weft$set(name, value, event, this.local);
    }
}
