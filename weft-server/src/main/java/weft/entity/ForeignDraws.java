package weft.entity;

import java.util.concurrent.atomic.AtomicLong;
import weft.Verify;

/**
 * For the verify mode: draws from the random numbers of the entities by threads that tick nothing. Paper's chunk workers create
 * entities while they generate chunks. A comparison that sets the numbers back and draws them again says nothing if one of these
 * draws came in between.
 */
public final class ForeignDraws {

    private static final AtomicLong STARTED = new AtomicLong();
    private static final AtomicLong FINISHED = new AtomicLong();

    private ForeignDraws() {
    }

    /** Before a draw by another thread. */
    public static void start() {
        STARTED.incrementAndGet();
    }

    public static void finish() {
        FINISHED.incrementAndGet();
    }

    /** At the start of a comparison, for {@link #check}. */
    public static long now() {
        return FINISHED.get();
    }

    /** {@link Verify#check} for a comparison that began at {@code since}. One that differs only counts if nobody else has drawn. */
    public static void check(final long since, final String what, final boolean same, final java.util.function.Supplier<String> detail) {
        if (!same && STARTED.get() != since) {
            Verify.check(what + ".foreign", true, detail);
        } else {
            Verify.check(what, same, detail);
        }
    }
}
