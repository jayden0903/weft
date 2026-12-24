package weft.compat.grim;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.InaccessibleObjectException;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import weft.Verify;
import weft.Weft;

/** Verify mode: what {@link Reads} has given is compared with what comes out when it is read now. */
public final class ReadCheck {

    public static final boolean ON = Weft.VERIFY;

    private ReadCheck() {
    }

    /**
     * @param given      the content of the wrapper that a listener gets
     * @param read       the content of one that has just read the same bytes
     * @param givenBack  what the first writes
     * @param readBack   what the second writes
     * @param givenIndex where the reader is after the first
     * @param readIndex  where the reader is after the second
     */
    public static void compare(final Class<?> type, final Object given, final Object read, final ByteBuf givenBack, final ByteBuf readBack, final int givenIndex, final int readIndex) {
        String where = differs(given, read, new java.util.IdentityHashMap<>());
        if (where == null && !ByteBufUtil.equals(givenBack, readBack)) {
            where = " written back";
        }
        if (where == null && givenIndex != readIndex) {
            where = " read up to " + givenIndex + " instead of " + readIndex;
        }
        final String found = where;
        Verify.check("grim.reads " + type.getSimpleName(), found == null, () -> found);
        givenBack.release();
        readBack.release();
    }

    /** The way to the first difference, null if there is none. */
    static @Nullable String differs(final @Nullable Object a, final @Nullable Object b, final Map<Object, Object> seen) {
        if (a == b) {
            return null;
        }
        if (a == null || b == null) {
            return ": " + a + " instead of " + b;
        }
        if (a instanceof final List<?> one && b instanceof final List<?> two) {
            if (one.size() != two.size()) {
                return ".size: " + one.size() + " instead of " + two.size();
            }
            final Iterator<?> others = two.iterator();
            int i = 0;
            for (final Object element : one) {
                final String where = differs(element, others.next(), seen);
                if (where != null) {
                    return "[" + i + "]" + where;
                }
                ++i;
            }
            return null;
        }
        if (a.getClass() != b.getClass()) {
            return ": a " + a.getClass().getName() + " instead of a " + b.getClass().getName();
        }
        if (a instanceof final Map<?, ?> one) {
            final Map<?, ?> two = (Map<?, ?>) b;
            if (!one.keySet().equals(two.keySet())) {
                return ".keys: " + one.keySet() + " instead of " + two.keySet();
            }
            for (final Map.Entry<?, ?> entry : one.entrySet()) {
                final String where = differs(entry.getValue(), two.get(entry.getKey()), seen);
                if (where != null) {
                    return "[" + entry.getKey() + "]" + where;
                }
            }
            return null;
        }
        if (a instanceof final Optional<?> one) {
            return differs(one.orElse(null), ((Optional<?>) b).orElse(null), seen);
        }
        if (a.getClass().isArray()) {
            final int length = Array.getLength(a);
            if (length != Array.getLength(b)) {
                return ".length";
            }
            for (int i = 0; i < length; ++i) {
                final String where = differs(Array.get(a, i), Array.get(b, i), seen);
                if (where != null) {
                    return "[" + i + "]" + where;
                }
            }
            return null;
        }
        final String name = a.getClass().getName();
        if (name.startsWith("java.") || a instanceof Set || a instanceof Collection || a instanceof Enum) {
            return a.equals(b) ? null : ": " + a + " instead of " + b;
        }
        if (name.endsWith(".protocol.player.User") || seen.put(a, b) == b) {
            return null; // the connection it was read for, which is another one
        }
        for (Class<?> type = a.getClass(); type != Object.class; type = type.getSuperclass()) {
            for (final Field field : type.getDeclaredFields()) {
                if ((field.getModifiers() & (Modifier.STATIC | Modifier.TRANSIENT)) != 0) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    final String where = differs(field.get(a), field.get(b), seen);
                    if (where != null) {
                        return "." + field.getName() + where;
                    }
                } catch (final IllegalAccessException | InaccessibleObjectException e) {
                    return a.equals(b) ? null : ": " + a + " instead of " + b;
                }
            }
        }
        return null;
    }
}
