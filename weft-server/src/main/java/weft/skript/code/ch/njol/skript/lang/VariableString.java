package weft.skript.code.ch.njol.skript.lang;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.event.Event;
import weft.Verify;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.Name;
import weft.skript.Names;
import weft.skript.SkriptPatches;
import weft.skript.code.ch.njol.skript.registrations.Classes;
import weft.skript.code.ch.njol.skript.structures.StructVariables.DefaultVariables;
import weft.skript.code.ch.njol.skript.util.StringMode;
import weft.skript.code.ch.njol.skript.util.chat.MessageComponent;
import weft.skript.code.ch.njol.skript.variables.Variables;
import weft.skript.code.org.skriptlang.skript.lang.script.Script;

public class VariableString {

    private Script script;
    private Object[] strings;
    private boolean isSimple;
    private String simple;
    private StringMode mode;

    /** The last text that was sent from here, see EffMessage. */
    @Add
    public Object weft$sent;

    /** The names of all places with the same text around the value: whether the case matters, the mode, the parts, null for the value. */
    @Add
    private static final ConcurrentHashMap<List<Object>, WeakReference<Names>> weft$shared = new ConcurrentHashMap<>();
    /** The finished names of this place, if it is the name of a variable. */
    @Add
    private volatile Names weft$names;

    private native String weft$toString(Event event);

    @Add
    public StringMode weft$mode() {
        return this.mode;
    }

    public native List<MessageComponent> getMessageComponents(Event event, StringBuilder unformatted);

    @Replace
    public String toString(final Event event) {
        if (this.isSimple || event == null || !SkriptPatches.CACHES.on()) {
            return this.weft$toString(event);
        }
        final StringMode mode = this.mode;
        final DefaultVariables data = mode == StringMode.VARIABLE_NAME && this.script != null ? this.script.getData(DefaultVariables.class) : null;
        if (data != null) {
            // wants to know the types as well
            return this.weft$toString(event);
        }
        final StringBuilder out = new StringBuilder();
        for (final Object part : this.strings) {
            if (part instanceof final Expression<?> expression) {
                out.append(Classes.toString(expression.getArray(event), true, mode));
            } else {
                out.append(part);
            }
        }
        return out.toString();
    }

    /**
     * @param user the script of the variable
     * @return null if Skript's own way has to be taken; nothing has been evaluated then
     */
    @Add
    public Name weft$name(final Event event, final Script user) {
        final Script script = this.script;
        if (script != null && script.getData(DefaultVariables.class) != null || user != script && user != null && user.getData(DefaultVariables.class) != null) {
            return null;
        }
        Names names = this.weft$names;
        if (names == null || names.insensitive != Variables.caseInsensitiveVariables) {
            names = this.weft$names(Variables.caseInsensitiveVariables);
        }
        if (names.only != null) {
            return names.only;
        }
        if (event == null) {
            return null;
        }
        if (names.value < 0) {
            return new Name(this.toString(event), names.insensitive);
        }
        final Object[] strings = this.strings;
        final Object[] values = ((Expression<?>) strings[names.value]).getArray(event);
        if (values != null && values.length == 1 && Names.isKey(values[0]) && Classes.weft$ownWriter(values[0].getClass())) {
            final Object key = values[0];
            Name name = names.get(key);
            if (name == null) {
                name = names.put(key, this.weft$text(names.value, values));
            } else if (Weft.VERIFY) {
                final Name fresh = new Name(this.weft$text(names.value, values), names.insensitive);
                Verify.check("skript.names", fresh.shown.equals(name.shown) && fresh.low.equals(name.low), () -> fresh.shown);
            }
            return name;
        }
        return new Name(this.weft$text(names.value, values), names.insensitive);
    }

    /** {@link #weft$name} of a place with one value, null for none. */
    @Add
    public Name weft$named(final Object value) {
        final Names names = this.weft$names;
        if (value == null || !Names.isKey(value) || !Classes.weft$ownWriter(value.getClass())) {
            return new Name(this.weft$text(names.value, value == null ? new Object[0] : new Object[]{value}), names.insensitive);
        }
        final Name name = names.get(value);
        return name == null ? names.put(value, this.weft$text(names.value, new Object[]{value})) : name;
    }

    @Add
    private String weft$text(final int value, final Object[] values) {
        final StringBuilder out = new StringBuilder();
        for (int i = 0; i < this.strings.length; ++i) {
            if (i == value) {
                out.append(Classes.toString(values, true, this.mode));
            } else {
                out.append(this.strings[i]);
            }
        }
        return out.toString();
    }

    @Add
    public Names weft$names(final boolean insensitive) {
        final Names names;
        if (this.isSimple) {
            names = new Names(insensitive, this.simple);
        } else {
            int value = -1;
            int count = 0;
            final List<Object> around = new ArrayList<>();
            around.add(insensitive);
            around.add(this.mode);
            for (int i = 0; i < this.strings.length; ++i) {
                if (this.strings[i] instanceof Expression) {
                    value = i;
                    ++count;
                    around.add(null);
                } else {
                    around.add(this.strings[i]);
                }
            }
            if (count == 1) {
                names = weft$shared(around, insensitive, value);
            } else {
                names = new Names(insensitive, -1);
            }
        }
        this.weft$names = names;
        return names;
    }

    @Add
    private static Names weft$shared(final List<Object> around, final boolean insensitive, final int value) {
        synchronized (weft$shared) {
            final WeakReference<Names> reference = weft$shared.get(around);
            Names names = reference == null ? null : reference.get();
            if (names == null) {
                if ((weft$shared.size() & 1023) == 1023) {
                    // texts of scripts that are not there any more
                    weft$shared.values().removeIf(old -> old.get() == null);
                }
                names = new Names(insensitive, value);
                weft$shared.put(around, new WeakReference<>(names));
            }
            return names;
        }
    }
}
