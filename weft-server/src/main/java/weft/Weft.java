package weft;

import java.util.Map;
import java.util.TreeMap;

/**
 * Global modes. The optimizations themselves are controlled by {@link Switch}.
 * <ul>
 * <li>{@code -Dweft.<name>=true|false} sets one switch</li>
 * <li>{@code -Dweft.all=false} turns everything off, which runs Paper's original code</li>
 * <li>{@code -Dweft.verify=true} also computes the original answer and reports differences ({@link Verify})</li>
 * <li>{@code -Dweft.timings=true} logs the time per tick phase ({@link Timings})</li>
 * <li>{@code -Dweft.ab=<name>,<name>|all} turns those switches on and off in short blocks and logs both sides ({@link AbTest})</li>
 * <li>{@code -Dweft.scale=0,1,3,7} changes the number of worker threads in short blocks and logs each ({@link ScaleTest})</li>
 * </ul>
 */
public final class Weft {

    public static final boolean VERIFY = Boolean.getBoolean("weft.verify");
    public static final boolean AB = System.getProperty("weft.ab") != null;
    public static final boolean SCALE = System.getProperty("weft.scale") != null;
    public static final boolean TIMINGS = AB || SCALE || Boolean.getBoolean("weft.timings");

    private static final Map<String, Boolean> SWITCHES = new TreeMap<>();

    private Weft() {
    }

    /** What {@code /weft flags} shows. The last call for a name counts. */
    public static void register(final String name, final boolean enabled) {
        synchronized (SWITCHES) {
            SWITCHES.put(name, enabled);
        }
    }

    /** The switches read so far (a switch appears once its class is loaded). */
    public static Map<String, Boolean> switches() {
        synchronized (SWITCHES) {
            return new TreeMap<>(SWITCHES);
        }
    }
}
