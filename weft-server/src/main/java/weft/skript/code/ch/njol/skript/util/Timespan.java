package weft.skript.code.ch.njol.skript.util;

public class Timespan {

    public native long getAs(TimePeriod period);

    public abstract static class TimePeriod {

        public static TimePeriod TICK;
    }
}
