package weft.world;

import ca.spottedleaf.concurrentutil.map.ConcurrentLong2ReferenceChainedHashTable;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import net.minecraft.server.level.Ticket;
import net.minecraft.util.SortedArraySet;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The chunks of one region that have tickets with a time limit, and a clock for these tickets. Every chunk that a player
 * leaves keeps such a ticket for ten seconds, and Paper counts each of them down in every tick. Here a ticket knows the
 * time on the clock at which it expires, and only then the tickets of its chunk are looked at. Where a hundred players are,
 * each chunk has a ticket of each of them.
 *
 * <p>Belongs to the ticket lock of its region, like the map that it is.</p>
 */
public final class TicketClock extends Long2IntOpenHashMap implements Predicate<Ticket<?>> {

    private static final Switch SWITCH = Switch.of("ticketclock", true);

    private long time;
    /** By time: the tickets that expire then, if nobody has removed them before. */
    private final Long2ObjectOpenHashMap<Page> calendar = new Long2ObjectOpenHashMap<>();
    /** By chunk: those of this tick. */
    private final Long2ObjectOpenHashMap<List<Ticket<?>>> due = new Long2ObjectOpenHashMap<>();
    private boolean stale; // Paper's countdown has moved the ends

    /** Of the calendar: tickets, and the chunk of each. */
    private static final class Page {
        final ArrayList<Ticket<?>> tickets = new ArrayList<>(4);
        final LongArrayList chunks = new LongArrayList(4);
    }

    private TicketClock() {
    }

    public static Long2IntOpenHashMap create() {
        return SWITCH.enabled() ? new TicketClock() : new Long2IntOpenHashMap();
    }

    public long time() {
        return this.time;
    }

    /** A ticket with a time limit was added to the region. */
    public static void add(final Long2IntOpenHashMap region, final Ticket<?> ticket, final long chunk) {
        if (region instanceof final TicketClock clock) {
            ticket.weft$setClock(clock);
            clock.enter(ticket, chunk);
        }
    }

    private void enter(final Ticket<?> ticket, final long chunk) {
        final Page page = this.calendar.computeIfAbsent(ticket.weft$end(), end -> new Page());
        page.tickets.add(ticket);
        page.chunks.add(chunk);
    }

    /**
     * Which tickets of this chunk may expire in this tick.
     *
     * @param asked what {@link #tick} has returned
     * @return null if all have to be asked
     */
    @Nullable
    public static List<Ticket<?>> due(final Long2IntOpenHashMap region, final Predicate<Ticket<?>> asked, final long chunk) {
        return asked == region ? ((TicketClock)region).due.getOrDefault(chunk, List.of()) : null;
    }

    /** Removes those that have expired and are still there. */
    public static void expire(final Long2IntOpenHashMap region, final List<Ticket<?>> due, final SortedArraySet<Ticket<?>> tickets) {
        final TicketClock clock = (TicketClock)region;
        for (int i = 0; i < due.size(); ++i) {
            final Ticket<?> ticket = due.get(i);
            // it can be gone, or have another end: then it is on another page as well
            if (ticket.weft$expires() && ticket.weft$end() <= clock.time && tickets.weft$removeSame(ticket) && Weft.VERIFY) {
                Verify.check("ticketclock.expired", ticket.weft$countdown <= 0L, () -> ticket + ", Paper has " + ticket.weft$countdown + " left");
            }
        }
        if (Weft.VERIFY) {
            for (final Ticket<?> ticket : tickets) {
                Verify.check("ticketclock.left", !clock.test(ticket), ticket::toString);
            }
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
            clock.stale = true; // the original moves the ends
            if (Weft.VERIFY) {
                clock.verify(tickets, false);
            }
            return original;
        }
        ++clock.time;
        if (clock.stale) {
            clock.stale = false;
            clock.calendar.clear();
            for (final LongIterator iterator = clock.keySet().iterator(); iterator.hasNext();) {
                final long chunk = iterator.nextLong();
                for (final Ticket<?> ticket : tickets.get(chunk)) {
                    if (ticket.weft$expires()) {
                        clock.enter(ticket, chunk);
                    }
                }
            }
        }
        clock.due.clear();
        final Page now = clock.calendar.remove(clock.time);
        if (now != null) {
            for (int i = 0; i < now.tickets.size(); ++i) {
                clock.due.computeIfAbsent(now.chunks.getLong(i), chunk -> new ArrayList<>(2)).add(now.tickets.get(i));
            }
        }
        if (Weft.VERIFY) {
            clock.verify(tickets, true);
        }
        return now == null ? null : clock;
    }

    /** Whether the ticket has expired. The ticket belongs to a chunk of the region. */
    @Override
    public boolean test(final Ticket<?> ticket) {
        if (!ticket.weft$expires()) {
            return false;
        }
        final long end = ticket.weft$end();
        if (Weft.VERIFY) {
            Verify.check("ticketclock.expiry", end <= this.time == ticket.weft$countdown <= 0L, () -> ticket + ", Paper has " + ticket.weft$countdown + " left");
        }
        return end <= this.time;
    }

    /** Paper's countdown, kept beside the clock. One that has reached zero needs a tick in which the tickets are looked at. */
    private void verify(final ConcurrentLong2ReferenceChainedHashTable<SortedArraySet<Ticket<?>>> tickets, final boolean compare) {
        for (final LongIterator iterator = this.keySet().iterator(); iterator.hasNext();) {
            final long chunk = iterator.nextLong();
            for (final Ticket<?> ticket : tickets.get(chunk)) {
                if (!ticket.weft$expires()) {
                    continue;
                }
                final long left = --ticket.weft$countdown;
                if (compare) {
                    Verify.check("ticketclock", ticket.weft$hasClock(this) && ticket.moonrise$getRemoveDelay() == left && (left > 0L || this.due.containsKey(chunk)),
                        () -> ticket + " at " + this.time + ", due " + this.due.containsKey(chunk) + ", Paper has " + left + " left");
                }
            }
        }
    }
}
