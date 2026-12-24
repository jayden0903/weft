package weft.skript.compile;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/** Looks into the tree that Skript has made of a script. The server cannot name its classes, and most of it is private. */
final class Tree {

    private Tree() {
    }

    static Object get(final Object target, final String field) {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            for (final Field candidate : type.getDeclaredFields()) {
                if (candidate.getName().equals(field) && !Modifier.isStatic(candidate.getModifiers())) {
                    try {
                        candidate.setAccessible(true);
                        return candidate.get(target);
                    } catch (final IllegalAccessException e) {
                        throw new IllegalStateException(e);
                    }
                }
            }
        }
        throw new IllegalStateException("no field " + field + " in " + target.getClass());
    }

    static boolean is(final Object target, final String field) {
        return (Boolean) get(target, field);
    }

    /** The class that has this method for an object of the given class, null if there is none. */
    static Class<?> owner(final Class<?> type, final String method, final int parameters, final Class<?> first) {
        for (Class<?> at = type; at != null; at = at.getSuperclass()) {
            for (final Method candidate : at.getDeclaredMethods()) {
                if (candidate.getName().equals(method) && candidate.getParameterCount() == parameters && !candidate.isBridge()
                    && (first == null || candidate.getParameterTypes()[0] == first)) {
                    return at;
                }
            }
        }
        return null;
    }

    static Object call(final Object target, final String method, final Object... arguments) {
        final Method found = method(target.getClass(), method, arguments);
        if (found == null) {
            throw new IllegalStateException("no method " + method + " in " + target.getClass());
        }
        try {
            found.setAccessible(true);
            return found.invoke(target, arguments);
        } catch (final IllegalAccessException e) {
            throw new IllegalStateException(e);
        } catch (final InvocationTargetException e) {
            throw new IllegalStateException(method + " of " + target.getClass(), e.getCause());
        }
    }

    private static Method method(final Class<?> type, final String name, final Object[] arguments) {
        for (Class<?> at = type; at != null; at = at.getSuperclass()) {
            final Method found = declared(at, name, arguments);
            if (found != null) {
                return found;
            }
        }
        // default methods
        for (Class<?> at = type; at != null; at = at.getSuperclass()) {
            for (final Class<?> parent : at.getInterfaces()) {
                final Method found = inherited(parent, name, arguments);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static Method inherited(final Class<?> type, final String name, final Object[] arguments) {
        final Method found = declared(type, name, arguments);
        if (found != null) {
            return found;
        }
        for (final Class<?> parent : type.getInterfaces()) {
            final Method above = inherited(parent, name, arguments);
            if (above != null) {
                return above;
            }
        }
        return null;
    }

    private static Method declared(final Class<?> type, final String name, final Object[] arguments) {
        next:
        for (final Method candidate : type.getDeclaredMethods()) {
            if (candidate.getName().equals(name) && candidate.getParameterCount() == arguments.length && !Modifier.isStatic(candidate.getModifiers()) && !Modifier.isAbstract(candidate.getModifiers())) {
                final Class<?>[] types = candidate.getParameterTypes();
                for (int i = 0; i < types.length; ++i) {
                    if (arguments[i] != null && !types[i].isPrimitive() && !types[i].isInstance(arguments[i])) {
                        continue next;
                    }
                }
                return candidate;
            }
        }
        return null;
    }

    /** Hands over what the fields of an object hold; what is in arrays and collections one by one. */
    static void children(final Object target, final Consumer<Object> to) {
        if (isByEvent(target)) {
            return;
        }
        if (target instanceof final Object[] array) {
            for (final Object part : array) {
                to.accept(part);
            }
            return;
        }
        if (target instanceof final Collection<?> collection) {
            new ArrayList<>(collection).forEach(to);
            return;
        }
        if (target instanceof final Map<?, ?> map) {
            final List<Object> all = new ArrayList<>(map.keySet());
            all.addAll(map.values());
            all.forEach(to);
            return;
        }
        for (Class<?> type = target.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            if (type.getName().equals("ch.njol.skript.lang.TriggerItem") || type.getName().equals("ch.njol.skript.lang.TriggerSection")) {
                break;
            }
            if (type.getName().equals("ch.njol.skript.expressions.base.EventValueExpression")) {
                // only what gives the value for each class of event, which the server thread adds to
                continue;
            }
            for (final Field field : type.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && !field.getType().isPrimitive()) {
                    try {
                        field.setAccessible(true);
                        to.accept(field.get(target));
                    } catch (final IllegalAccessException e) {
                        throw new IllegalStateException(e);
                    }
                }
            }
        }
    }

    /**
     * What an element remembers for each event, like the values of a loop. Nothing of the script is in there, and the server
     * thread uses it at the same time: even looking at a weak map takes out what is gone, which can lose what is put in.
     */
    private static boolean isByEvent(final Object target) {
        return target instanceof WeakHashMap || target.getClass().getName().startsWith("java.util.Collections$SetFromMap")
            || target.getClass().getName().startsWith("java.util.Collections$Synchronized");
    }

    static boolean extendsClass(final Class<?> type, final String name) {
        for (Class<?> at = type; at != null; at = at.getSuperclass()) {
            if (at.getName().equals(name)) {
                return true;
            }
        }
        return false;
    }

    static boolean implementsInterface(final Class<?> type, final String name) {
        for (Class<?> at = type; at != null; at = at.getSuperclass()) {
            for (final Class<?> parent : at.getInterfaces()) {
                if (parent.getName().equals(name) || implementsInterface(parent, name)) {
                    return true;
                }
            }
        }
        return false;
    }
}
