package weft.lane;

import weft.Switch;
import weft.area.AreaThread;
import weft.area.Crew;
import weft.area.Here;

/**
 * What an area thread has not begun yet when it sees that it stands more than it works.
 *
 * <p>For each listener an area thread {@link Lane#call calls} for the server thread: it goes to sleep, that one wakes up, runs the listener, and wakes the caller. With a free processor for both that takes some
 * microseconds. While many players join there is none: the network threads and the compiler of Java want more than the machine has, and each of the two has to wait for its turn on a processor, again and
 * again. A second went by like that for the packets of a hundred players, while both threads together worked for a third of it. So whoever goes through a list of turns with an area thread asks between two
 * of them {@link #isDue whether} the calls have already cost more than the work, and then the server thread does {@link #rest what is left}, in the same order, with the same random numbers: it waits for
 * the area anyway.</p>
 *
 * <p>The other half is not to give such an area to an area thread at all: {@link #price} is what a call really costs just now.</p>
 */
public final class HandOver {

    /** Off: whoever has begun with an area goes on to its end. */
    private static final Switch SWITCH = Switch.of("lane.handover", true);
    /** Off: a call always costs {@link #LEAST}. */
    private static final Switch PRICE = Switch.of("lane.price", true);
    /** So long calls may keep an area thread before anybody asks what it has done in this time. */
    private static final long LOST_NANOS = Long.getLong("weft.lane.lostMicros", 1_000L) * 1_000L;
    /** One long wait can be chance. */
    private static final int CALLS = 4;
    /** What a call of an area thread costs more than one of the server thread if both have a processor: noticing it, cold caches, waking the caller. The caller waits as long, or longer. Nanoseconds. */
    public static final double LEAST = Long.getLong("weft.lane.callNanos", 2_500L);
    /** Nothing is that dear for long, but a thread can lose its processor in a call. */
    private static final double MOST = 2_000_000.0;
    /** While nobody calls, a dear price is forgotten slowly: half of it in about ten seconds. */
    private static final double FORGETS = 1.0 / 300.0;

    /** Main thread. */
    private static double price = LEAST;
    private static long calls;
    private static long lost;

    // of the part that the server thread does for an area thread. Main thread only
    private static boolean inPart;
    private static boolean listens;
    private static long opened;
    private static long openedAt;
    private static long listenerNanos;

    private HandOver() {
    }

    // ---- area threads

    /** Whoever runs an area begins with it, or with the second half of its tick. */
    public static void begin(final Here here) {
        if (here.ofAreaThread) {
            here.callsBefore = here.calls;
            here.waitedBefore = here.waited;
            here.servedBefore = here.served;
            here.since = System.nanoTime();
        }
    }

    /** Between two turns: whether the calls since {@link #begin} have kept this thread longer than its own work, not counting what the server thread did in them. */
    public static boolean isDue(final Here here) {
        if (!here.ofAreaThread) {
            return false;
        }
        final long waited = here.waited - here.waitedBefore;
        final long lost = waited - (here.served - here.servedBefore);
        return lost > LOST_NANOS && here.calls - here.callsBefore >= CALLS && lost > System.nanoTime() - here.since - waited && SWITCH.on();
    }

    /** The server thread does this, a whole part of the tick of the area, and the caller stands until it is over. Between two turns. {@code Here.now()} is another one in it. */
    public static void rest(final Here here, final Runnable work) {
        LaneStats.phase();
        part(here, work);
    }

    /** The same for {@link Phase}. Afterwards the caller has the numbers that it would have if it had done it itself. */
    static int part(final Here here, final Runnable work) {
        final long[] sums = new long[2];
        Lane.call(here, () -> {
            final boolean outer = inPart;
            final long outerOpened = opened;
            final long outerNanos = listenerNanos;
            final long others = Lane.othersNanos();
            final long start = System.nanoTime();
            inPart = true;
            opened = listenerNanos = 0L;
            try {
                work.run();
            } finally {
                sums[0] = opened;
                sums[1] = System.nanoTime() - start - listenerNanos - (Lane.othersNanos() - others);
                inPart = outer;
                opened = outerOpened;
                listenerNanos = outerNanos;
            }
        });
        here.calls += sums[0];
        here.inParts += sums[0];
        here.waited -= sums[1];
        here.served -= sums[1];
        return (int)sums[0];
    }

    // ---- main thread

    /** Around a call that the server thread serves, also between two turns of a part: what it hears does not count for that. */
    static boolean pause() {
        final boolean before = inPart;
        inPart = false;
        return before;
    }

    static void goOn(final boolean before) {
        inPart = before;
    }

    /** Listeners are about to run in a lane turn. */
    static boolean opens() {
        if (!inPart || listens) {
            return false;
        }
        listens = true;
        ++opened;
        openedAt = System.nanoTime();
        return true;
    }

    /** Whether it was {@link #opens} that said true. */
    static boolean closes() {
        if (!listens) {
            return false;
        }
        listens = false;
        listenerNanos += System.nanoTime() - openedAt;
        return true;
    }

    /** What a call of an area thread costs more than one of the server thread, in nanoseconds, as it was in the last ticks. */
    public static double price() {
        return PRICE.on() ? price : LEAST;
    }

    /** All areas of a tick are done. */
    public static void endAreas() {
        long calls = 0L;
        long lost = 0L;
        AreaThread thread;
        for (int i = 0; (thread = Crew.started(i)) != null; ++i) { // all of them, not only those that take part now: else the sums jump
            calls += thread.weft$here.calls - thread.weft$here.inParts;
            lost += thread.weft$here.waited - thread.weft$here.served;
        }
        price = next(price, calls - HandOver.calls, lost - HandOver.lost);
        HandOver.calls = calls;
        HandOver.lost = lost;
    }

    /** Up at once, and down with the number of calls. */
    static double next(final double price, final long calls, final long lost) {
        if (calls <= 0L || lost < 0L) { // other threads than in the last tick
            return price + (LEAST - price) * FORGETS;
        }
        final double now = Math.min(MOST, Math.max(LEAST, (double)lost / calls));
        return price + (now - price) * (now > price ? calls / (calls + 4.0) : calls / (calls + 100.0));
    }
}
