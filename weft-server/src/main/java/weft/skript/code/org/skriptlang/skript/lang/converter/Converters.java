package weft.skript.code.org.skriptlang.skript.lang.converter;

import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.PerTypes;
import weft.skript.SkriptPatches;

public final class Converters {

    /** In front of Skript's own map, which is asked under a lock. Both keep the first answer for good. */
    @Add
    private static final PerTypes weft$known = new PerTypes();

    private static native <A, B> ConverterInfo<A, B> weft$getConverterInfo(Class<A> first, Class<B> second);

    public static native <F, T> T convert(F from, Class<T> type);

    public static native <F, T> T convert(F from, Class<? extends T>[] types);

    @Replace
    @SuppressWarnings("unchecked")
    public static <A, B> ConverterInfo<A, B> getConverterInfo(final Class<A> first, final Class<B> second) {
        if (!SkriptPatches.CACHES.on() || first == null) {
            return weft$getConverterInfo(first, second);
        }
        final Object known = weft$known.get(first, second, null);
        if (known == null) {
            final ConverterInfo<A, B> info = weft$getConverterInfo(first, second);
            weft$known.put(first, second, null, info);
            return info;
        }
        return known == PerTypes.NOTHING ? null : (ConverterInfo<A, B>) known;
    }
}
