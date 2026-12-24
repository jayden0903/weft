package weft;

/**
 * One optimization that can be turned off. Keep it in a {@code static final} field: this is a record because the JIT
 * treats record components as constants, so a disabled path costs nothing.
 *
 * <p>State that an optimization maintains (counters, caches) must be kept up to date whenever {@link #enabled()} is
 * true. Only the use of that state is decided by {@link #on()}: an A/B test flips it between ticks.</p>
 */
public record Switch(String name, boolean enabled, boolean tested, int bit) {

    private static final String ALL = System.getProperty("weft.all");
    private static final String AB = System.getProperty("weft.ab");

    public Switch(final String name, final boolean enabled, final boolean tested) {
        this(name, enabled, tested, tested ? AbTest.bit(AB, name) : 0);
    }

    /** @param byDefault true for exact single-threaded optimizations, false for anything still experimental */
    public static Switch of(final String name, final boolean byDefault) {
        final String own = System.getProperty("weft." + name);
        final boolean enabled;
        if (own != null) {
            enabled = Boolean.parseBoolean(own);
        } else {
            // weft.all=true does not enable experimental features
            enabled = byDefault && (ALL == null || Boolean.parseBoolean(ALL));
        }
        Weft.register(name, enabled);
        final boolean named = AB != null && ("," + AB + ",").contains("," + name + ",");
        if (named) {
            // a switch that is off by default needs its own option as well
            org.slf4j.LoggerFactory.getLogger(Switch.class).info("[weft-ab] {} {}", name, enabled ? "is tested" : "is off, BOTH SIDES ARE THE SAME: add -Dweft." + name + "=true");
        }
        return new Switch(name, enabled, named || AB != null && AB.equals("all"));
    }

    /** Whether to use the optimized path right now. */
    public boolean on() {
        return this.enabled && (!Weft.AB || !this.tested || (AbTest.on & this.bit) != 0);
    }
}
