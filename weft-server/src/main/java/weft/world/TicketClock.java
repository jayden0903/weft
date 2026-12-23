package weft.world;

import ca.spottedleaf.concurrentutil.map.ConcurrentLong2ReferenceChainedHashTable;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import java.util.function.Predicate;
import net.minecraft.server.level.Ticket;
import net.minecraft.util.SortedArraySet;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The chunks of one region that have tickets with a time limit, and a clock for these tickets. Every chunk that a player
 * leaves keeps such a ticket for ten seconds, and Paper counts each of them down in every tick. Here a ticket knows the
 * time on the clock at which it expires, and only when the first of a region does, the tickets there are looked at.
 *
 * <p>Belongs to the ticket lock of its region, like the map that it is.</p>
 */
public final class TicketClock extends Long2IntOpenHashMap implements Predicate<Ticket<?>> {

    private static final Switch SWITCH = Switch.of("ticketclock", true);

    private long time;
    /** No ticket expires before that. */
    private long next = Long.MAX_VALUE;

    private TicketClock() {
    }

    public static Long2IntOpenHashMap create() {
        return SWITCH.enabled() ? new TicketClock() : new Long2IntOpenHashMap();
    }

    public long time() {
        return this.time;
    }

    /** A ticket with a time limit was added to the region. */
    public static void add(final Long2IntOpenHashMap region, final Ticket<?> ticket) {
        if (region instanceof final TicketClock clock) {
            ticket.weft$setClock(clock);
            clock.next = Math.min(clock.next, ticket.weft$end());
        }
    }

    /**
     * One tick passes.
     *
     * @param original counts down and says whether the ticket has expired
     * @return what to ask for each ticket of the region, or null if none expires in this tick
     */
    public static Predicate<Ticket<?>> tick(
        final Long2IntOpenHashMap region, final Predicate<Ticket<?>> original, final ConcurrentLong2ReferenceChainedHashTable<SortedArraySet<Ticket<?>>> tickets
    ) {
        if (!(region instanceof final TicketClock clock)) {
            return original;
        }
        if (!SWITCH.on()) {
            clock.next = Long.MIN_VALUE; // the original moves the ends
            if (Weft.VERIFY) {
                clock.verify(tickets, false);
            }
            return original;
        }
        ++clock.time;
        if (Weft.VERIFY) {
            clock.verify(tickets, true);
        }
        if (clock.time < clock.next) {
            return null;
        }
        clock.next = Long.MAX_VALUE;
        return clock;
    }

    /** Whether the ticket has expired. Asked for all tickets of the region. */
    @Override
    public boolean test(final Ticket<?> ticket) {
        if (!ticket.weft$expires()) {
            return false;
        }
        final long end = ticket.weft$end();
        if (Weft.VERIFY) {
            Verify.check("ticketclock.expiry", end <= this.time == ticket.weft$countdown <= 0L, () -> ticket + ", Paper has " + ticket.weft$countdown + " left");
        }
        if (end <= this.time) {
            return true;
        }
        this.next = Math.min(this.next, end);
        return false;
    }

    /** Paper's countdown, kept beside the clock. One that has reached zero needs a tick in which the tickets are looked at. */
    private void verify(final ConcurrentLong2ReferenceChainedHashTable<SortedArraySet<Ticket<?>>> tickets, final boolean compare) {
        for (final LongIterator iterator = this.keySet().iterator(); iterator.hasNext();) {
            for (final Ticket<?> ticket : tickets.get(iterator.nextLong())) {
                if (!ticket.weft$expires()) {
                    continue;
                }
                final long left = --ticket.weft$countdown;
                if (compare) {
                    Verify.check("ticketclock", ticket.weft$hasClock(this) && ticket.moonrise$getRemoveDelay() == left && (left > 0L || this.time >= this.next),
                        () -> ticket + " at " + this.time + ", next look at " + this.next + ", Paper has " + left + " left");
                }
            }
        }
    }
}
