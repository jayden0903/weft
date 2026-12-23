package weft.skript.code.ch.njol.skript.registrations;

import java.util.List;
import weft.Verify;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.PerClass;
import weft.skript.SkriptPatches;
import weft.skript.code.ch.njol.skript.classes.ClassInfo;
import weft.skript.code.ch.njol.skript.classes.Parser;
import weft.skript.code.ch.njol.skript.util.StringMode;
import weft.skript.code.ch.njol.skript.variables.SerializedVariable;

public abstract class Classes {

    /** The type whose parser writes objects of a class; FALSE if there is none. */
    @Add
    private static final PerClass weft$writer = new PerClass();
    /** TRUE if values of the class are stored in variables as they are. */
    @Add
    private static final PerClass weft$asIs = new PerClass();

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
        return weft$writer(type) instanceof final ClassInfo<?> info && info.getParser().getClass().getClassLoader() == Classes.class.getClassLoader();
    }

    @Add
    public static boolean weft$asIs(final Class<?> type) {
        final PerClass.Slot slot = weft$asIs.get(type);
        Object asIs = slot.value;
        if (asIs == null) {
            asIs = getSuperClassInfo(type).getSerializeAs() == null;
            slot.value = asIs;
        }
        return asIs == Boolean.TRUE;
    }
}
