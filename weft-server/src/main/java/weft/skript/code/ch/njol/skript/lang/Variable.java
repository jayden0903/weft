package weft.skript.code.ch.njol.skript.lang;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import weft.Verify;
import weft.Weft;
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
