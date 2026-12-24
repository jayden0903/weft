package weft.skript.code.ch.njol.util.coll;

import weft.compat.ClassTemplate.Replace;
import weft.skript.SkriptPatches;

public abstract class CollectionUtils {

    private static native <T> T weft$getRandom(T[] values);

    /** A number in a script is one value of one, each time that it is read. Nobody knows where the generator is, so it need not be asked for that. */
    @Replace
    public static <T> T getRandom(final T[] values) {
        return values != null && values.length == 1 && SkriptPatches.CACHES.on() ? values[0] : weft$getRandom(values);
    }
}
