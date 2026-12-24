package weft.skript.code.ch.njol.skript.registrations;

import java.util.List;
import java.util.UUID;
import weft.Verify;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.PerClass;
import weft.skript.SkriptPatches;
import weft.skript.code.ch.njol.skript.classes.ClassInfo;
import weft.skript.code.ch.njol.skript.classes.Parser;
import weft.skript.code.ch.njol.skript.util.Date;
import weft.skript.code.ch.njol.skript.util.StringMode;
import weft.skript.code.ch.njol.skript.variables.SerializedVariable;

public abstract class Classes {

    /** The type whose parser writes objects of a class; FALSE if there is none. */
    @Add
    private static final PerClass weft$writer = new PerClass();
    /** TRUE if values of the class are stored in variables as they are. */
    @Add
    private static final PerClass weft$asIs = new PerClass();

    /** Whether texts, whole and other numbers, true and false, dates and ids are neither cloned nor changed for a variable. Seldom anything else is in one. */
    @Add
    private static boolean weft$usual;

    /** {@link #weft$ownWriter} for texts, and for ids. */
    @Add
    private static boolean weft$ownText;
    @Add
    private static boolean weft$ownIds;

    /** FALSE if a variable gets a value of the class as it is. */
    @Add
    private static final PerClass weft$clones = new PerClass();

    public static native Object clone(Object value);

    public static native String toString(Object value);

    public static native String toString(Object value, StringMode mode);

    public static native <T> ClassInfo<T> getExactClassInfo(Class<T> type);

    public static native <T> ClassInfo<? super T> getSuperClassInfo(Class<T> type);

    public static native List<ClassInfo<?>> getClassInfos();

    public static native SerializedVariable.Value serialize(Object value);

    public static native String toString(Object[] objects, boolean and, StringMode mode);

    private static native String weft$toString(Object object, StringMode mode, int flags);

    @Replace
    @SuppressWarnings("unchecked")
    private static String toString(final Object object, final StringMode mode, final int flags) {
        if (object == null || !SkriptPatches.CACHES.on()) {
            return weft$toString(object, mode, flags);
        }
        final Class<?> type = object.getClass();
        if (mode == StringMode.DEBUG || type.isArray() || !(weft$writer(type) instanceof final ClassInfo<?> info)) {
            return weft$toString(object, mode, flags);
        }
        final Parser<Object> parser = (Parser<Object>) info.getParser();
        final String text = mode == StringMode.MESSAGE ? parser.toString(object, flags) : parser.toString(object, mode);
        if (Weft.VERIFY) {
            Verify.check("skript.cache", java.util.Objects.equals(text, weft$toString(object, mode, flags)), () -> "text of " + type);
        }
        return text;
    }

    /** The search of Skript's own method. It fails as long as types can still be registered. */
    @Add
    private static Object weft$writer(final Class<?> type) {
        final PerClass.Slot slot = weft$writer.get(type);
        Object writer = slot.value;
        if (writer == null) {
            writer = Boolean.FALSE;
            for (final ClassInfo<?> info : getClassInfos()) {
                if (info.getParser() != null && info.getC().isAssignableFrom(type)) {
                    writer = info;
                    break;
                }
            }
            slot.publish(writer);
        }
        return writer;
    }

    /** Whether Skript's own parser writes values of this class, one of {@link weft.skript.Names#isKey}. */
    @Add
    public static boolean weft$ownWriter(final Class<?> type) {
        if (type == String.class && weft$ownText || type == UUID.class && weft$ownIds) {
            return true;
        }
        final boolean own = weft$writer(type) instanceof final ClassInfo<?> info && info.getParser().getClass().getClassLoader() == Classes.class.getClassLoader();
        if (type == String.class) {
            weft$ownText = own;
        } else if (type == UUID.class) {
            weft$ownIds = own;
        }
        return own;
    }

    /** {@link #clone(Object)}; most types have nothing to clone. */
    @Add
    public static Object weft$clone(final Object value) {
        if (value == null) {
            return null;
        }
        return weft$usual && weft$isUsual(value.getClass()) ? value : weft$cloneOther(value);
    }

    @Add
    private static Object weft$cloneOther(final Object value) {
        final Class<?> type = value.getClass();
        final PerClass.Slot slot = weft$clones.get(type);
        Object clones = slot.value;
        if (clones == null) {
            clones = type.isArray() || getSuperClassInfo(type).getCloner() != null;
            slot.value = clones;
        }
        return clones == Boolean.TRUE ? clone(value) : value;
    }

    @Add
    public static boolean weft$asIs(final Class<?> type) {
        return weft$usual && weft$isUsual(type) || weft$isOtherAsIs(type);
    }

    @Add
    private static boolean weft$isOtherAsIs(final Class<?> type) {
        final PerClass.Slot slot = weft$asIs.get(type);
        Object asIs = slot.value;
        if (asIs == null) {
            asIs = getSuperClassInfo(type).getSerializeAs() == null;
            slot.value = asIs;
            if (!weft$usual) {
                weft$usual = weft$isPlain(String.class) && weft$isPlain(Long.class) && weft$isPlain(Double.class) && weft$isPlain(Boolean.class) && weft$isPlain(Date.class)
                    && weft$isPlain(UUID.class);
            }
        }
        return asIs == Boolean.TRUE;
    }

    @Add
    private static boolean weft$isUsual(final Class<?> type) {
        return type == String.class || type == Long.class || type == Double.class || type == Boolean.class || type == Date.class || type == UUID.class;
    }

    @Add
    private static boolean weft$isPlain(final Class<?> type) {
        return getSuperClassInfo(type).getCloner() == null && getSuperClassInfo(type).getSerializeAs() == null;
    }
}
