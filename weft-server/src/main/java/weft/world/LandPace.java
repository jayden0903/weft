package weft.world;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import javax.annotation.Nullable;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import weft.Switch;

/**
 * Land for many joining players at once, while the ticks are too long already. Every chunk that becomes full or begins to tick costs the server thread something in that tick, and its mobs in all of
 * those after it, so the faster the land comes, the slower the server runs for those who are playing. Here the ticks go first: how many chunks take these two steps in a tick follows the length of
 * the last ones.
 *
 * <ul>
 * <li>While a tick takes less than {@link #FREE}, or fewer than {@link #LEAST} players wait for land, nothing changes.</li>
 * <li>Otherwise there is a number of chunks per tick for all players together, which falls with the square of the length: at twice the length it is a quarter. It never becomes zero.</li>
 * <li>All who wait get the same share of it. A share below one chunk is saved up until it is one, so everybody's turn comes.</li>
 * <li>The chunks next to a player do not count: they always come at once. Nor do those that have taken the step already because of somebody else, so in a crowd that stands or moves on land that is
 * there nobody waits.</li>
 * <li>First the land, then its mobs: who has all of his land gets more chunks that begin to tick than somebody who still waits for land.</li>
 * </ul>
 *
 * <p>Each player gets his chunks in the same order as ever, only the moment is another one.</p>
 */
public final class LandPace {

    private static final Switch SWITCH = Switch.of("chunkloader.pace", true);
    /** The tick length up to which nothing is held back. */
    static final long FREE = Math.max(0, Integer.getInteger("weft.chunkloader.pace.free", 40)) * 1_000_000L;
    /** One tick. */
    static final long FULL_TICK = 50_000_000L;
    /** A few players may have all of it at once: that is over soon. */
    static final int LEAST = 8;

    /** So many times the usual share of chunks that begin to tick for a player who has all of his land. */
    static final int AFTER = 2;

    /** Chunks that are loaded and become full: they get their entities, and are sent. */
    public static final LandPace FULL = new LandPace(Integer.getInteger("weft.chunkloader.pace.full", 170), 3);
    /** Full chunks that begin to tick. */
    public static final LandPace TICKING = new LandPace(Integer.getInteger("weft.chunkloader.pace.ticking", 48), 2);

    /** Which tick it is, so that a player who is looked at several times in one does not get several shares. */
    private static volatile int tick;
    // server thread
    private static final long[] LAST = new long[5];
    private static int ticks;
    private static long started;
    private static long took;

    /** For all players together in a tick of 50 ms. Zero or less: no limit. */
    private final int most;
    /** So many chunks away from the player are free. */
    private final int near;
    /** Players who have asked in this tick for a chunk that is further away and not there yet. */
    private final AtomicInteger waiting = new AtomicInteger();
    /** Chunks per player in this tick. */
    private volatile double share = Double.POSITIVE_INFINITY;

    LandPace(final int most, final int near) {
        this.most = most;
        this.near = near;
    }

    /** Whether the chunk has taken the step already. */
    private boolean isThere(final @Nullable LevelChunk chunk) {
        return chunk != null && (this == FULL || chunk.getFullStatus().isOrAfter(FullChunkStatus.ENTITY_TICKING));
    }

    /** Server thread, at the start and at the end of each tick. */
    public static void tick(final boolean starts) {
        final long now = System.nanoTime();
        if (!starts) {
            took = now - started;
            return;
        }
        if (started != 0L) {
            LAST[ticks++ % LAST.length] = length(took, now - started);
        }
        started = now;
        final long length = SWITCH.on() ? middle(LAST, ticks) : 0L;
        FULL.begin(length);
        TICKING.begin(length);
        ++tick;
    }

    /**
     * How long a tick was. What the server thread does between two ticks counts too if it makes the next one late, but not if the thread has only slept.
     *
     * @param period from the start of the tick to that of the next one
     */
    static long length(final long took, final long period) {
        return took > FREE && period > FULL_TICK ? period : took;
    }

    /** The one in the middle of the last ticks: a single long one changes nothing. */
    static long middle(final long[] last, final int count) {
        final int size = Math.min(count, last.length);
        if (size == 0) {
            return 0L;
        }
        final long[] sorted = Arrays.copyOf(last, size);
        Arrays.sort(sorted);
        return sorted[size / 2];
    }

    /** Chunks per tick for all players together. */
    static double chunks(final int most, final long length) {
        if (length <= FREE || most <= 0) {
            return Double.POSITIVE_INFINITY;
        }
        final double part = (double)FULL_TICK / length;
        return Math.max(1.0, most * part * part);
    }

    /** Whether anybody is held back in this tick. */
    public static boolean isHeld() {
        return FULL.share != Double.POSITIVE_INFINITY || TICKING.share != Double.POSITIVE_INFINITY;
    }

    void begin(final long length) {
        final int players = this.waiting.getAndSet(0);
        this.share = players < LEAST ? Double.POSITIVE_INFINITY : chunks(this.most, length) / players;
    }

    /** What a player has left. Belongs to his chunk loader, and is used by one thread at a time. */
    public static final class Turn {

        private final LandPace pace;
        private double saved;
        private int seen;

        /** @param id another one for each player, so that shares below one do not all become a chunk in the same tick */
        public Turn(final LandPace pace, final long id) {
            this.pace = pace;
            this.saved = id * 0.6180339887498949 % 1.0;
            this.seen = tick - 1;
        }

        /** Whether anybody is held back in this tick. */
        public boolean isHeld() {
            return this.pace.share != Double.POSITIVE_INFINITY;
        }

        /**
         * Whether the next chunk of the player may take the step now. If not, he waits for the next tick.
         *
         * @param distance to the player, in chunks, the larger one of the two directions
         * @param hasLand whether all of his land is there
         */
        public boolean takes(final ServerLevel world, final int chunkX, final int chunkZ, final int distance, final boolean hasLand) {
            return distance <= this.pace.near || this.pace.isThere(world.weft$chunk(chunkX, chunkZ)) || this.takesFar(tick, hasLand ? AFTER : 1);
        }

        boolean takesFar(final int now, final int times) {
            final double share = this.pace.share;
            if (this.seen != now) {
                this.seen = now;
                this.pace.waiting.incrementAndGet();
                if (share != Double.POSITIVE_INFINITY) {
                    this.saved = Math.min(this.saved, 1.0) + share * times; // who could not use his share has at most one chunk more later
                }
            }
            if (share == Double.POSITIVE_INFINITY) {
                return true;
            }
            if (this.saved < 1.0) {
                return false;
            }
            this.saved -= 1.0;
            return true;
        }
    }
}
