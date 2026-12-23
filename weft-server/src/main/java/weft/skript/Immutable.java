package weft.skript;

import java.util.Set;
import java.util.UUID;

/** Classes of values that nobody can change, so that any thread can read them at any time. */
public final class Immutable {

    private static final Set<Class<?>> TYPES = Set.of(String.class, Boolean.class, Byte.class, Short.class, Integer.class, Long.class, Float.class, Double.class, UUID.class);

    private Immutable() {
    }

    public static boolean is(final Class<?> type) {
        return TYPES.contains(type);
    }
}
