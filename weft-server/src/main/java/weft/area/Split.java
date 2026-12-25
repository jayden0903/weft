package weft.area;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;
import javax.annotation.Nullable;

/**
 * A long step of a job that one thread does, cut into numbered pieces: whoever has nothing else to do takes some of them, see {@link Crew#offer}. Used again and again by one thread after the other, never by two
 * at once.
 */
public final class Split implements Crew.Pieces {

    private final IntConsumer piece;
    private final AtomicInteger next = new AtomicInteger();
    /** So many threads are at a piece, or about to look for one. */
    private final AtomicInteger inside = new AtomicInteger();
    /** How many pieces there are, 0 while nobody may take one. Whoever takes one reads it after {@link #inside} is raised and before {@link #next} is: then it is not over before he is out again. */
    private volatile int open;
    @Nullable private volatile Throwable failure;

    /** @param piece does the piece of this number. By any thread */
    public Split(final IntConsumer piece) {
        this.piece = piece;
    }

    /** All pieces are done afterwards, and each of them once. Throws what one of them has thrown. */
    public void run(final int count) throws Throwable {
        this.failure = null;
        this.next.set(0);
        this.open = count;
        Crew.offer(this);
        this.take();
        this.open = 0;
        Crew.offer(null);
        while (this.inside.get() != 0) {
            Thread.onSpinWait();
        }
        final Throwable failure = this.failure;
        if (failure != null) {
            this.failure = null;
            throw failure;
        }
    }

    @Override
    public boolean has() {
        return this.next.get() < this.open;
    }

    @Override
    public void take() {
        this.inside.getAndIncrement();
        try {
            final int count = this.open;
            for (int number; count != 0 && (number = this.next.getAndIncrement()) < count; ) {
                this.piece.accept(number);
            }
        } catch (final Throwable thrown) {
            this.failure = thrown;
        } finally {
            this.inside.getAndDecrement();
        }
    }
}
