package weft.skript;

import java.util.UUID;

/** Classes of values that nobody can change, so that any thread can read them at any time. */
public final class Immutable {

    private Immutable() {
    }

    public static boolean is(final Class<?> type) {
        // one after the other, because a set would first have to be fetched into the cache
        return type == String.class || type == Long.class || type == Double.class || type == Boolean.class || type == UUID.class
            || type == Integer.class || type == Float.class || type == Byte.class || type == Short.class;
    }
}
