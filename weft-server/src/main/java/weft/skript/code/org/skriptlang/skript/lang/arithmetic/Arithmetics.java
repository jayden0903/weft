package weft.skript.code.org.skriptlang.skript.lang.arithmetic;

import java.util.ArrayList;
import java.util.List;
import weft.Verify;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.PerTypes;
import weft.skript.SkriptPatches;

public final class Arithmetics {

    /** The operations by left type; a new one after a registration. */
    @Add
    private static volatile PerTypes weft$byLeft = new PerTypes();
    /** The operation by both types. Skript does not ask for these again either. */
    @Add
    private static final PerTypes weft$byBoth = new PerTypes();

    private static native <T> List<OperationInfo<T, ?, ?>> weft$getOperations(Operator operator, Class<T> type);

    private static native <L, R> OperationInfo<L, R, ?> weft$getOperationInfo(Operator operator, Class<L> left, Class<R> right);

    private static native <L, R, T> void weft$registerOperation(Operator operator, Class<L> left, Class<R> right, Class<T> result, Operation<L, R, T> operation);

    public static native <T> T getDefaultValue(Class<T> type);

    public static native <L, R, T> OperationInfo<L, R, T> lookupOperationInfo(Operator operator, Class<L> left, Class<R> right, Class<T> result);

    @Replace
    public static <L, R, T> void registerOperation(final Operator operator, final Class<L> left, final Class<R> right, final Class<T> result, final Operation<L, R, T> operation) {
        weft$registerOperation(operator, left, right, result, operation);
        weft$byLeft = new PerTypes();
    }

    @Replace
    @SuppressWarnings("unchecked")
    public static <T> List<OperationInfo<T, ?, ?>> getOperations(final Operator operator, final Class<T> type) {
        if (!SkriptPatches.CACHES.on() || type == null) {
            return weft$getOperations(operator, type);
        }
        final PerTypes all = weft$byLeft;
        final Object known = all.get(type, operator, null);
        if (known == null) {
            final List<OperationInfo<T, ?, ?>> found = weft$getOperations(operator, type);
            all.put(type, operator, null, List.copyOf(found));
            return found;
        }
        if (Weft.VERIFY) {
            Verify.check("skript.cache", all != weft$byLeft || known.equals(weft$getOperations(operator, type)), () -> "operations of " + type);
        }
        // the caller may change it, as before
        return new ArrayList<>((List<OperationInfo<T, ?, ?>>) known);
    }

    @Replace
    @SuppressWarnings("unchecked")
    public static <L, R> OperationInfo<L, R, ?> getOperationInfo(final Operator operator, final Class<L> left, final Class<R> right) {
        if (!SkriptPatches.CACHES.on() || left == null) {
            return weft$getOperationInfo(operator, left, right);
        }
        final Object known = weft$byBoth.get(left, operator, right);
        if (known == null) {
            final OperationInfo<L, R, ?> info = weft$getOperationInfo(operator, left, right);
            weft$byBoth.put(left, operator, right, info);
            return info;
        }
        return known == PerTypes.NOTHING ? null : (OperationInfo<L, R, ?>) known;
    }
}
