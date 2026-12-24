package weft.skript.code.ch.njol.skript.lang.function;

import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.SkriptPatches;

public class ScriptFunction<T> extends Function<T> {

    private ThreadLocal<Boolean> returnValueSet;
    private ThreadLocal<T[]> returnValues;
    private ThreadLocal<String[]> returnKeys;

    private native boolean weft$resetReturnValue();

    /** The single value that Skript's own way has left, or null. */
    @Add
    public Object weft$returned() {
        final T[] values = this.returnValues.get();
        this.resetReturnValue();
        return values == null || values.length == 0 ? null : values[0];
    }

    /** Leaves the places empty instead of taking them out of the thread's table at every call and putting them in again. */
    @Replace
    public boolean resetReturnValue() {
        if (!SkriptPatches.CACHES.on()) {
            return this.weft$resetReturnValue();
        }
        this.returnValueSet.set(Boolean.FALSE);
        this.returnValues.set(null);
        if (this.returnKeys.get() != null) {
            this.returnKeys.set(null);
        }
        return true;
    }
}
