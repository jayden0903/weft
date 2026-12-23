package weft.turn;

import ca.spottedleaf.moonrise.common.util.ThreadUnsafeRandom;
import weft.entity.RandomState;

/**
 * A random generator that everybody shares, like {@code Level.random}. In a {@link Turn} with numbers of its own
 * ({@link Turn#ownRandom}) it hands out those. Otherwise it is Paper's generator.
 */
public class TurnRandom extends ThreadUnsafeRandom {

    public TurnRandom(final long seed) {
        super(seed);
    }

    // Whoever takes numbers back means those of the turn

    @Override
    public RandomState weft$state() {
        final ThreadUnsafeRandom random = Turns.haveOwnRandom() ? Turn.currentRandom() : null;
        if (random == null) {
            return super.weft$state();
        }
        final RandomState state = random.weft$state();
        return new RandomState(this, state.value(), state.hasGaussian(), state.gaussian());
    }

    @Override
    public void weft$restore(final RandomState state) {
        final ThreadUnsafeRandom random = Turns.haveOwnRandom() ? Turn.currentRandom() : null;
        if (random == null) {
            super.weft$restore(state);
        } else {
            random.weft$restore(new RandomState(random, state.value(), state.hasGaussian(), state.gaussian()));
        }
    }

    @Override
    public long weft$value() {
        final ThreadUnsafeRandom random = Turns.haveOwnRandom() ? Turn.currentRandom() : null;
        return random == null ? super.weft$value() : random.weft$value();
    }

    @Override
    public void weft$value(final long value) {
        final ThreadUnsafeRandom random = Turns.haveOwnRandom() ? Turn.currentRandom() : null;
        if (random == null) {
            super.weft$value(value);
        } else {
            random.weft$value(value);
        }
    }

    @Override
    public int next(final int bits) {
        if (Turns.haveOwnRandom()) {
            final ThreadUnsafeRandom random = Turn.currentRandom();
            if (random != null) {
                return random.next(bits);
            }
        }
        return super.next(bits);
    }

    @Override
    public int nextInt() {
        if (Turns.haveOwnRandom()) {
            final ThreadUnsafeRandom random = Turn.currentRandom();
            if (random != null) {
                return random.nextInt();
            }
        }
        return super.nextInt();
    }

    @Override
    public double nextGaussian() {
        if (Turns.haveOwnRandom()) {
            final ThreadUnsafeRandom random = Turn.currentRandom();
            if (random != null) {
                return random.nextGaussian();
            }
        }
        return super.nextGaussian();
    }
}
