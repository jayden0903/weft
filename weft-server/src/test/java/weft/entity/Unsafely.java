package weft.entity;

import java.lang.reflect.Field;
import sun.misc.Unsafe;

/** Objects of the server without a server: no constructor runs. */
public final class Unsafely {

    private static final Unsafe UNSAFE;

    static {
        try {
            final Field field = Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            UNSAFE = (Unsafe) field.get(null);
        } catch (final ReflectiveOperationException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private Unsafely() {
    }

    public static <T> T allocate(final Class<T> type) throws InstantiationException {
        return type.cast(UNSAFE.allocateInstance(type));
    }

    public static void set(final Class<?> owner, final String field, final Object object, final Object value) throws NoSuchFieldException {
        UNSAFE.putObject(object, UNSAFE.objectFieldOffset(owner.getDeclaredField(field)), value);
    }

    public static void set(final Class<?> owner, final String field, final Object object, final int value) throws NoSuchFieldException {
        UNSAFE.putInt(object, UNSAFE.objectFieldOffset(owner.getDeclaredField(field)), value);
    }

    public static void set(final Class<?> owner, final String field, final Object object, final boolean value) throws NoSuchFieldException {
        UNSAFE.putBoolean(object, UNSAFE.objectFieldOffset(owner.getDeclaredField(field)), value);
    }

    public static Object get(final Class<?> owner, final String field, final Object object) throws NoSuchFieldException {
        return UNSAFE.getObject(object, UNSAFE.objectFieldOffset(owner.getDeclaredField(field)));
    }
}
