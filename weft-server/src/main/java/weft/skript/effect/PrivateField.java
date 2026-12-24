package weft.skript.effect;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;

/** A field of a class of Skript that cannot get a method to read it, because the class is another one in other versions. */
public record PrivateField(MethodHandle getter) {

    public static PrivateField of(final Class<?> owner, final String name) {
        try {
            final Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return new PrivateField(MethodHandles.lookup().unreflectGetter(field).asType(MethodType.methodType(Object.class, Object.class)));
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException(e); // the class file is one that is known
        }
    }

    public Object get(final Object owner) {
        try {
            return (Object) this.getter.invokeExact(owner);
        } catch (final Throwable e) {
            throw new IllegalStateException(e);
        }
    }
}
