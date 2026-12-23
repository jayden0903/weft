package weft.world;

import net.minecraft.util.RandomSource;

/**
 * Finds the successes in a long series of independent rolls without rolling each one.
 *
 * <p>A roll that succeeds with probability {@code p} has the risk {@code -ln(1 - p)}. The risk that passes until the next
 * success is exponentially distributed, so it is drawn once and every failed roll takes its part from it. The first
 * success is then roll {@code n} with probability {@code exp(-(r1 + .. + r(n-1))) - exp(-(r1 + .. + rn))}, which is
 * {@code (1 - p1) * .. * (1 - p(n-1)) * pn}, the same as with dice. What is left does not depend on how long ago it was
 * drawn, so it may be kept between ticks and used for any mix of rolls.</p>
 */
public final class Hazard {

    private final RandomSource random;
    private double left;

    public Hazard(final RandomSource random) {
        this.random = random;
        this.draw();
    }

    /** The risk of one roll with the given chance to succeed. The risks of several rolls may be added up. */
    public static double of(final double chance) {
        return -Math.log1p(-chance);
    }

    private void draw() {
        // Not nextDouble(): Minecraft computes it with float precision, and one in 2^25 results is exactly 1. The logarithm
        // would be infinite, and nothing in this world would ever succeed again.
        final double chance = (this.random.nextLong() >>> 11) * 0x1.0p-53;
        this.left = -Math.log(1.0 - chance);
    }

    /** For rolls that all have the risk 0. */
    static Hazard never() {
        return new Hazard(Double.POSITIVE_INFINITY);
    }

    private Hazard(final double left) {
        this.random = null;
        this.left = left;
    }

    /**
     * {@link #passes} for one entry of each list after the other, in the order a[from], b[from], a[from + 1], ..
     *
     * @return the first index where a or b does not pass (then neither of the two is done yet), or {@code to}
     */
    static int passAll(final Hazard a, final double[] risksA, final Hazard b, final double[] risksB, final int from, final int to) {
        double leftA = a.left;
        double leftB = b.left;
        int i = from;
        for (; i < to && leftA >= risksA[i] && leftB >= risksB[i]; ++i) {
            leftA -= risksA[i];
            leftB -= risksB[i];
        }
        a.left = leftA;
        b.left = leftB;
        return i;
    }

    /** {@link #passes} for the entries from .. to - 1. Returns the first that does not pass (then it is not done yet), or {@code to}. */
    int passAll(final double[] risks, final int from, final int to) {
        double left = this.left;
        int i = from;
        for (; i < to && left >= risks[i]; ++i) {
            left -= risks[i];
        }
        this.left = left;
        return i;
    }

    /** True if all rolls with this total risk fail; they are done then. Otherwise at least one succeeds, and nothing is done yet. */
    public boolean passes(final double risk) {
        if (this.left < risk) {
            return false;
        }
        this.left -= risk;
        return true;
    }

    /** One roll. */
    public boolean hits(final double risk) {
        if (this.passes(risk)) {
            return false;
        }
        this.draw();
        return true;
    }
}
