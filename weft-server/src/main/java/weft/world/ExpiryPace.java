package weft.world;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.PrimitiveIterator;
import weft.Switch;

/**
 * When many players leave or are teleported in one moment, the chunks around all of them run out of tickets in one tick five seconds later: 31,000 for a hundred spread players, each
 * of which gets another status, loses its entities and tells its neighbours. Paper does all that in this one tick.
 *
 * <p>Here enough of them have their turn in a tick, and the others wait for the next one, where they come before everything that runs out by then. In a region that has no turn at all
 * the clock of the tickets stands still for this tick. This is not Paper's moment any more: in such a crowd of chunks the last ones unload a second or two later, in the same order. A
 * flying player, or a few who leave together, stay below the limit, and then nothing changes.</p>
 *
 * <p>One per level, server thread (or the thread that ticks the level).</p>
 */
public final class ExpiryPace {

    private static final Switch SWITCH = Switch.of("ticketclock.pace", true);
    /** Chunks that may lose their level in a tick. */
    private static final int MOST = Math.max(1, Integer.getInteger("weft.ticketclock.most", 1200));

    private LongArrayList waiting = new LongArrayList();
    private LongArrayList next = new LongArrayList();
    private int lost;

    /** At the start of a tick: the regions in the order in which they have their turn. */
    public PrimitiveIterator.OfLong regions(final PrimitiveIterator.OfLong regions) {
        this.lost = 0;
        if (this.waiting.isEmpty()) {
            return regions;
        }
        // those that have waited, then the others
        final LongArrayList first = this.waiting;
        this.waiting = this.next;
        this.next = first;
        this.waiting.clear();
        final LongOpenHashSet known = new LongOpenHashSet(first);
        while (regions.hasNext()) {
            final long region = regions.nextLong();
            if (known.add(region)) {
                first.add(region);
            }
        }
        return first.iterator();
    }

    /** A chunk has lost its level or got another one. */
    public void count() {
        ++this.lost;
    }

    public boolean isFull() {
        return this.lost >= MOST && SWITCH.on();
    }

    /** Whether so many chunks could be too many for this tick. */
    boolean mayBeTooMany(final int chunks) {
        return this.lost + chunks > MOST && SWITCH.on();
    }

    /** @return whether the region has to wait for the next tick, as others have used up this one */
    public boolean postpones(final long region) {
        if (!this.isFull()) {
            return false;
        }
        this.waiting.add(region);
        return true;
    }

    /** The region has done a part of its chunks and goes on in the next tick. */
    void goesOn(final long region) {
        this.waiting.add(region);
    }
}
