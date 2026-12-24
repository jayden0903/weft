package weft.skript.code.ch.njol.skript;

import weft.skript.code.ch.njol.skript.lang.TriggerItem;
import weft.skript.code.ch.njol.skript.util.EmptyStacktraceException;

public final class Skript {

    public static final double EPSILON_MULT = 1.00001;

    public static native boolean debug();

    public static native boolean logVeryHigh();

    public static native EmptyStacktraceException exception(Throwable cause, String... info);

    public static native EmptyStacktraceException exception(Throwable cause, TriggerItem item, String... info);

    public static native void markErrored();

    public static native void adminBroadcast(String message);
}
