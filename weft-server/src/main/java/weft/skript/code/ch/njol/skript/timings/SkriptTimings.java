package weft.skript.code.ch.njol.skript.timings;

public class SkriptTimings {

    public static native Object start(String name);

    public static native void stop(Object timing);

    public static native boolean enabled();
}
