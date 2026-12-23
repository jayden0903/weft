package weft.state;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.level.ServerLevel;
import weft.MainEpoch;
import weft.Switch;

/**
 * Whether the tables of the server are used by more than one tick thread right now.
 *
 * <p>The tables of a level are not divided between its areas. Each entry belongs to the area of its chunk or entity, and only that area writes
 * it. What a table itself needs, so that others can read it at the same time, is done in one of three ways:</p>
 * <ul>
 * <li><b>locked</b>: changes that are rare take the lock of the level's tables, which is its {@code EntityLookup}, in every case. A lock that nobody else wants
 * costs less than 20 ns. Code of plugins never runs under it, and no other lock of the server is taken under it</li>
 * <li><b>versions</b>: a reader that could look at the entries of others compares a number before and after, and reads again if it has changed</li>
 * <li><b>replaced</b>: what others may be iterating over is not changed but replaced by a changed copy</li>
 * </ul>
 * <p>The last two cost something in places that run all the time, so they are only done while {@link #isShared()}.</p>
 *
 * <p>Written by the server thread while it is alone, so it needs no fence: whoever is given work afterwards sees it.</p>
 */
public final class Shared {

    /** Off: nothing is prepared for other threads. Areas and teams must not run then. */
    public static final Switch SWITCH = Switch.of("sharedstate", true);

    /** For tests: everything is done as if several threads ticked, by one. */
    private static final Switch PRETEND = Switch.of("pretendshared", false);

    private static boolean shared;
    private static boolean pretending;
    /** Grows with every {@link #begin} and {@link #reached}. */
    private static int round;
    private static List<ServerLevel> levels = List.of();

    private Shared() {
    }

    /** False as long as one thread does everything. */
    public static boolean isShared() {
        return SWITCH.enabled() && shared;
    }

    /**
     * Server thread at the end of the front, before the first area or turn is given to another thread.
     *
     * @param used the levels in which more than one thread is going to work
     */
    public static void begin(final Iterable<ServerLevel> used) {
        if (!SWITCH.enabled()) {
            throw new IllegalStateException("weft.sharedstate is off, the tables are only good for one thread");
        }
        final List<ServerLevel> levels = new ArrayList<>();
        for (final ServerLevel level : used) {
            level.weft$share();
            levels.add(level);
        }
        Shared.levels = levels;
        ++round;
        shared = true;
    }

    /** Before the level ticks, and {@link #endPretend} afterwards. Only does something with {@link #PRETEND}: then the whole level is one area. */
    public static void pretend(final ServerLevel level) {
        if (!PRETEND.on() || shared) {
            return;
        }
        if (level.weft$areaAt == null) {
            final AreaState whole = new AreaState(level);
            level.weft$areaStates.add(whole);
            level.weft$areaAt = (chunkX, chunkZ) -> whole;
        }
        begin(List.of(level));
        pretending = true;
        TurnState.now().area = level.weft$areaStates.getFirst();
    }

    /** Only ends what {@link #pretend} has begun: whoever shares levels for longer than one of them ticks does not lose them here. */
    public static void endPretend() {
        if (pretending) {
            pretending = false;
            end();
        }
    }

    /** Server thread, when all others are done. */
    public static void end() {
        if (!shared) {
            return;
        }
        TurnState.now().area = null;
        shared = false;
        MainEpoch.changed(); // listeners of areas may have run since the number of the server thread was looked at
        for (final ServerLevel level : levels) {
            level.weft$unshare();
        }
        levels = List.of();
    }

    /** Server thread: code of a plugin has changed something in areas that are at rest, other than that of the turn it was called for. */
    public static void reached() {
        ++round;
    }

    static int round() {
        return round;
    }
}
