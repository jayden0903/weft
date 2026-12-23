package weft.skript.code.ch.njol.skript.classes;

import weft.skript.code.ch.njol.skript.util.StringMode;

public abstract class Parser<T> {

    public abstract String toString(T object, int flags);

    public final native String toString(T object, StringMode mode);
}
