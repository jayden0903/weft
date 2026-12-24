package weft.skript.code.org.skriptlang.skript.common.function;

import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.compile.Still;
import weft.skript.code.ch.njol.skript.lang.function.Functions;

public final class FunctionReference<T> {

    private Function<T> cachedFunction;

    private native void weft$invalidateCache();

    @Replace
    public void invalidateCache() {
        this.weft$invalidateCache();
        Still.forget();
    }

    /** Whether the function that is called is still this one, and nobody wants to hear of the call. */
    @Add
    public boolean weft$is(final Object known) {
        return this.cachedFunction == known && !Functions.callFunctionEvents;
    }
}
