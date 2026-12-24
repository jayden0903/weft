package weft.skript.code.ch.njol.skript.lang.util;

import java.util.function.Predicate;

public abstract class SimpleExpression<T> {

    public static native <T> boolean check(T[] values, Predicate<? super T> checker, boolean invert, boolean and);
}
