package weft.skript.code.org.skriptlang.skript.lang.comparator;

import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.PerTypes;
import weft.skript.SkriptPatches;

public final class Comparators {

    /** In front of Skript's own map, which is asked under a lock. Both keep the first answer for good. */
    @Add
    private static final PerTypes weft$known = new PerTypes();

    private static native <A, B> ComparatorInfo<A, B> weft$getComparatorInfo(Class<A> first, Class<B> second);

    public static native <T1, T2> Comparator<T1, T2> getComparator(Class<T1> first, Class<T2> second);

    public static native <T1, T2> Relation compare(T1 first, T2 second);

    @Replace
    @SuppressWarnings("unchecked")
    public static <A, B> ComparatorInfo<A, B> getComparatorInfo(final Class<A> first, final Class<B> second) {
        if (!SkriptPatches.CACHES.on() || first == null) {
            return weft$getComparatorInfo(first, second);
        }
        final Object known = weft$known.get(first, second, null);
        if (known == null) {
            final ComparatorInfo<A, B> info = weft$getComparatorInfo(first, second);
            weft$known.put(first, second, null, info);
            return info;
        }
        return known == PerTypes.NOTHING ? null : (ComparatorInfo<A, B>) known;
    }
}
