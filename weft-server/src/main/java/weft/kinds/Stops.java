package weft.kinds;

/**
 * Why the turn of a player's chunk loader, taken ahead of the tick, went no further than it did. The tick asks whether one of the reasons is gone: only then there is something for it to do, and it goes through the queues
 * again. So nothing comes later than it would without the turn ahead.
 *
 * <p>What the turn itself has made possible does not count: a chunk that it has asked for and that is there already takes its next step in the next turn, one tick later, as ever.</p>
 */
public final class Stops {

    /** The limits per second. */
    public static final int LOADS = 1;
    public static final int GENERATIONS = 2;
    public static final int SENDS = 4;
    /** {@link weft.world.LandPace}: every tick has a new share. */
    public static final int PACE = 8;

    /** What the reasons are asked of. */
    public interface Look {

        /** Whether the chunk was read, whatever its status. */
        boolean weft$isLoaded(long chunk);

        /** Whether it is a full one. */
        boolean weft$isFull(long chunk);

        /** Whether this limit lets at least one more chunk pass. */
        boolean weft$gives(int limit, long time);
    }

    private boolean waitsForLoaded;
    private long loaded;
    private boolean waitsForFull;
    private long full;
    private int limits;

    /** A turn begins. */
    public void clear() {
        this.waitsForLoaded = false;
        this.waitsForFull = false;
        this.limits = 0;
    }

    /** It has come to a chunk that is not read yet. */
    public void waitsForLoaded(final long chunk) {
        this.waitsForLoaded = true;
        this.loaded = chunk;
    }

    /** It has come to a chunk that is not full yet. */
    public void waitsForFull(final long chunk) {
        this.waitsForFull = true;
        this.full = chunk;
    }

    /** It could have gone further without this limit. */
    public void limited(final int limit) {
        this.limits |= limit;
    }

    public boolean isLimited(final int limit) {
        return (this.limits & limit) != 0;
    }

    /** Whether the turn would go further now. */
    public boolean areOver(final Look look, final long time) {
        if (this.waitsForLoaded && look.weft$isLoaded(this.loaded) || this.waitsForFull && look.weft$isFull(this.full)) {
            return true;
        }
        for (int limits = this.limits; limits != 0; limits &= limits - 1) {
            final int limit = Integer.lowestOneBit(limits);
            if (limit == PACE || look.weft$gives(limit, time)) {
                return true;
            }
        }
        return false;
    }
}
