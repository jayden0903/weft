package weft.skript.compile;

import java.util.function.DoublePredicate;

/**
 * A number that comes from one number of the player, like {@code (x of player) / 16}. It is worked out in the same steps as
 * Skript does it, and each step only rises or only falls with that number, rounding included. So whatever is true at two
 * places is true everywhere between them, and asking at the ends of a stretch is enough.
 */
final class Moving {

    /** The numbers of a player. */
    static final int X = 0;
    static final int Y = 1;
    static final int Z = 2;
    static final int YAW = 3;
    static final int PITCH = 4;
    static final int COUNT = 5;

    enum Step { ITSELF, PLUS, MINUS, FROM, TIMES, BY, MODULO }

    final int probe;
    private final Moving of;
    private final Step step;
    private final double by;
    private final boolean rises;

    Moving(final int probe) {
        this(probe, null, Step.ITSELF, 0.0, true);
    }

    private Moving(final int probe, final Moving of, final Step step, final double by, final boolean rises) {
        this.probe = probe;
        this.of = of;
        this.step = step;
        this.by = by;
        this.rises = rises;
    }

    /** null if it does not only rise or only fall with this step. */
    Moving then(final Step next, final double number) {
        if (!Double.isFinite(number) || (next == Step.TIMES || next == Step.BY) && number == 0.0) {
            return null;
        }
        final boolean same = next == Step.FROM ? false : next != Step.TIMES && next != Step.BY || number > 0.0;
        return new Moving(this.probe, this, next, number, this.rises == same);
    }

    /** Whether Skript has a Float here. */
    boolean isFloat() {
        return this.of == null && this.probe >= YAW;
    }

    double at(final double number) {
        if (this.of == null) {
            return number;
        }
        final double value = this.of.at(number);
        return switch (this.step) {
            case ITSELF -> value;
            case PLUS -> value + this.by;
            case MINUS -> value - this.by;
            case FROM -> this.by - value;
            case TIMES -> value * this.by;
            case BY -> value / this.by;
            // only between two multiples, see Sight.modulo
            case MODULO -> (value % this.by + this.by) % this.by;
        };
    }

    /** About where this has the value. */
    private double where(final double value, final double now) {
        if (this.of == null) {
            return value;
        }
        return this.of.where(switch (this.step) {
            case ITSELF -> value;
            case PLUS -> value - this.by;
            case MINUS -> value + this.by;
            case FROM -> this.by - value;
            case TIMES -> value / this.by;
            case BY -> value * this.by;
            case MODULO -> {
                final double below = this.of.at(now);
                yield below + (value - this.at(now));
            }
        }, now);
    }

    /**
     * Narrows the stretch to where the predicate says true, which it does now.
     *
     * @param from the values between which it does so, or nearly
     */
    void keep(final double[] low, final double[] high, final double now, final double from, final double to, final DoublePredicate same) {
        final double one = this.where(this.rises ? from : to, now);
        final double other = this.where(this.rises ? to : from, now);
        low[this.probe] = Math.max(low[this.probe], end(one, now, same, false));
        high[this.probe] = Math.min(high[this.probe], end(other, now, same, true));
    }

    private static final double FAR = 1.0e9;

    private static double end(final double guess, final double now, final DoublePredicate same, final boolean above) {
        double end = guess != guess ? now : Math.max(-FAR, Math.min(FAR, guess));
        if (above ? end <= now : end >= now) {
            return now;
        }
        // a little back from the edge at first
        double back = 1.0e-12 * (1.0 + Math.abs(end));
        for (int i = 0; i < 6; ++i) {
            if (same.test(end)) {
                return end;
            }
            end = above ? end - back : end + back;
            back *= 100.0;
            if (above ? end <= now : end >= now) {
                return now;
            }
        }
        return now;
    }
}
