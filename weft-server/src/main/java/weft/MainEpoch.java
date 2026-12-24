package weft;

import java.util.concurrent.atomic.AtomicInteger;
import weft.state.Shared;
import weft.state.TurnState;

/**
 * Changes whenever code we do not control may have run in this turn's thread. A cache of something that such code can
 * change remembers the number it was built at and checks its inputs again once the number is different:
 * <pre>
 * final int epoch = MainEpoch.now();
 * if (this.seen != epoch) {
 *     this.seen = epoch;
 *     // compare or rebuild; keep this cheap, a busy listener changes the number hundreds of times per tick
 * }
 * </pre>
 *
 * <p>It changes before and after the listeners of a synchronous event, and before and after chunk system work on the
 * main thread (chunk loads and unloads, ticket updates), which can run while a caller waits for a chunk or between two
 * scheduled block ticks.</p>
 *
 * <p>It does <b>not</b> change for scheduler tasks, commands, or a plugin class that overrides a server method, and not
 * for changes that the server's own code makes. So it is only enough on its own within one phase of the tick whose own
 * code is known. Code that can run inside a listener must not rely on it: a listener may change something twice.</p>
 *
 * <p>While areas run each {@link TurnState} has its own number, or the listeners of one area would empty the caches of all. Code of plugins only reaches
 * other areas while those are at rest, and whoever lets it do so has to call {@link Shared#reached}. The numbers are given out once in the whole server, so an entity
 * whose area runs on another thread in the next tick never finds an old number again.</p>
 */
public final class MainEpoch {

    /** Server thread only. Counts up from 0. */
    private static int value;

    /** How often {@link #value} changed only because the server had counted a mob. */
    private static int ownChanges;

    /** For {@link TurnState}. Starts far away from {@link #value}. */
    private static final AtomicInteger LAST = new AtomicInteger(Integer.MIN_VALUE);

    /** Compare for equality, it may overflow. */
    public static int now() {
        return Shared.isShared() ? TurnState.now().epoch() : value;
    }

    /** Like {@link #now}, but the server's own mob counts do not change it: as long as it is the same, no plugin code ran and no chunk was loaded. */
    public static int foreign() {
        return Shared.isShared() ? TurnState.now().foreignEpoch() : value - ownChanges;
    }

    /** Code that we do not control is about to run, or has run. */
    public static void changed() {
        weft.net.TrackerPass.finish("foreign code");
        weft.net.ChunkSends.beforeForeignCode();
        if (Shared.isShared()) {
            TurnState.now().foreignCode();
        } else {
            ++value;
        }
    }

    /** The server has counted a mob for the players around it. */
    public static void countedMob() {
        if (Shared.isShared()) {
            TurnState.now().countedMob();
        } else {
            ++value;
            ++ownChanges;
        }
    }

    /** A number that nobody has had before. */
    public static int next() {
        return LAST.getAndIncrement();
    }

    private MainEpoch() {
    }
}
