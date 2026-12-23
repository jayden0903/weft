package weft.entity;

import java.util.Arrays;
import weft.Switch;

/**
 * How far the players of a level can have moved since an earlier moment, as one number that only grows: in every interval
 * (a tick) by the longest way that any player made in it. Whoever knows how far away the players were keeps
 * <ul>
 * <li>{@link #start()} at that moment, <b>not</b> {@link #now()}, and</li>
 * <li>the distance.</li>
 * </ul>
 * Later no player can have come nearer, and none can be farther away, than by {@code now() - start} plus the own way.
 *
 * <p>{@code now()} would be wrong: if player A has already made 5 blocks in this tick, the clock stands at 5, and it stays there
 * when player B makes his 5 blocks a moment later. B's way only counts from the start of the interval.</p>
 *
 * <p>Another set of players is a {@link #reset}: the clock jumps by {@link #RESET}, and distances are not kept as longer than
 * that, so that no answer from before proves anything. State of the kind "a counter that only grows". One thread writes.</p>
 */
public final class DistanceClock {

    public static final Switch SWITCH = Switch.of("distanceclock", true);

    /** Longer distances have to be kept as this one. */
    public static final double RESET = 4096.0;
    /** To be left free in every comparison: the sums are rounded, and distances may be kept as float. */
    public static final double SLACK = 1.0E-2;
    /** Beyond it a step would be lost in the rounding. About 16 million resets. */
    private static final double END = 0x1p36;
    /** Added to every step, more than the rounding can take away below {@link #END}. */
    private static final double ROUNDING = 0x1p-16;

    private double now;
    private double start;
    /** What each player has made in this interval. */
    private double[] ways = {};

    /** Goes on from the last answers of another one, with the way that the same players make from now on. */
    void follow(final DistanceClock other, final int players) {
        this.now = other.now;
        this.start = other.start;
        if (this.ways.length == players) {
            Arrays.fill(this.ways, 0.0);
        } else {
            this.ways = new double[players];
        }
    }

    /**
     * After several clocks have followed this one in an interval, each for some of the players: answers of every one of them are right for this one too.
     *
     * @return whether this one has to be {@link #reset} when all have been joined, because the other one was
     */
    boolean join(final DistanceClock other) {
        this.now = Math.max(this.now, other.now);
        return other.start != this.start;
    }

    public double now() {
        return this.now;
    }

    /** What an answer has to keep. NaN if there are no answers any more; every comparison with it is false. */
    public double start() {
        return this.now < END ? this.start : Double.NaN;
    }

    /** A new interval. When this is called does not matter for the answers, only for how long they last. */
    public void nextInterval() {
        this.start = this.now;
        Arrays.fill(this.ways, 0.0);
    }

    /** From now on these are other players, or one of them was moved to a place that has nothing to do with the last one. */
    public void reset(final int players) {
        this.now += RESET;
        this.start = this.now;
        if (this.ways.length == players) {
            Arrays.fill(this.ways, 0.0);
        } else {
            this.ways = new double[players];
        }
    }

    /** @param way at least the distance between the last position and the new one */
    public void moved(final int player, final double way) {
        final double sum = this.ways[player] + way + ROUNDING;
        if (!(sum < RESET)) { // also NaN
            this.reset(this.ways.length);
            return;
        }
        this.ways[player] = sum;
        if (this.start + sum > this.now) {
            this.now = this.start + sum;
        }
    }
}
