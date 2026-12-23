package weft.state;

import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;

/** For a sequence that several areas draw from. Each number is drawn by one thread; who draws first is not decided. */
public final class LockedRandom implements RandomSource {

    private final RandomSource random;
    private final Object lock;

    public LockedRandom(final RandomSource random, final Object lock) {
        this.random = random;
        this.lock = lock;
    }

    @Override
    public RandomSource fork() {
        synchronized (this.lock) {
            return this.random.fork();
        }
    }

    @Override
    public PositionalRandomFactory forkPositional() {
        synchronized (this.lock) {
            return this.random.forkPositional();
        }
    }

    @Override
    public void setSeed(final long seed) {
        synchronized (this.lock) {
            this.random.setSeed(seed);
        }
    }

    @Override
    public int nextInt() {
        synchronized (this.lock) {
            return this.random.nextInt();
        }
    }

    @Override
    public int nextInt(final int bound) {
        synchronized (this.lock) {
            return this.random.nextInt(bound);
        }
    }

    @Override
    public long nextLong() {
        synchronized (this.lock) {
            return this.random.nextLong();
        }
    }

    @Override
    public boolean nextBoolean() {
        synchronized (this.lock) {
            return this.random.nextBoolean();
        }
    }

    @Override
    public float nextFloat() {
        synchronized (this.lock) {
            return this.random.nextFloat();
        }
    }

    @Override
    public double nextDouble() {
        synchronized (this.lock) {
            return this.random.nextDouble();
        }
    }

    @Override
    public double nextGaussian() {
        synchronized (this.lock) {
            return this.random.nextGaussian();
        }
    }
}
