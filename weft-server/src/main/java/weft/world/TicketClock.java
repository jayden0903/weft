package weft.world;

import ca.spottedleaf.concurrentutil.map.ConcurrentLong2ReferenceChainedHashTable;
import it.unimi.dsi.fastutil.HashCommon;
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
    private static final Switch DUE = Switch.of("ticketclock.due", true);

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
    public static int expire(final Long2IntOpenHashMap region, final List<Ticket<?>> due, final SortedArraySet<Ticket<?>> tickets) {
        final TicketClock clock = (TicketClock)region;
        final int before = tickets.size();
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
        return before - tickets.size();
    }

    /** Whether few of the chunks have something to do in this tick, so that nobody has to go through all of them, or so many that not all of them may have their turn. */
    public static boolean isShort(final Long2IntOpenHashMap region, final Predicate<Ticket<?>> asked, final ExpiryPace pace) {
        return asked == region && DUE.on() && (((TicketClock)region).due.size() < region.size() || pace.mayBeTooMany(((TicketClock)region).due.size()));
    }

    /** What to do for a chunk. */
    public interface Due {

        /** @return how many of its tickets are gone */
        int expire(long chunk, List<Ticket<?>> tickets);
    }

    /**
     * The chunks whose tickets run out in this tick, in the order in which Paper's loop over the region comes to them. The region has the same table afterwards as after that loop, so that the
     * order is the same the next time as well: in this order the chunks lose their level, and in the end are unloaded.
     *
     * @param pace says when enough chunks have lost their level: the others are due in the next tick
     */
    public static void forEachDue(final Long2IntOpenHashMap region, final long regionKey, final ExpiryPace pace, final Due task) {
        final TicketClock clock = (TicketClock)region;
        final long[] chunks = clock.due.keySet().toLongArray();
        clock.sort(chunks);
        LongArrayList moved = null;
        boolean full = false;
        for (final long chunk : chunks) {
            if (moved != null && moved.contains(chunk)) {
                continue; // later
            }
            if (full || pace.isFull()) {
                full = true;
                clock.postpone(chunk);
                continue;
            }
            if (clock.expireAt(chunk, task)) {
                if (chunk == 0L) {
                    clock.containsNullKey = false;
                } else {
                    moved = clock.shift(clock.place(chunk), moved);
                }
                --clock.size;
            }
        }
        if (moved != null) { // the iterator remembers those that it has moved to a place behind it, and comes to them at the end
            for (int i = 0; i < moved.size(); ++i) {
                final long chunk = moved.getLong(i);
                if (!clock.due.containsKey(chunk)) {
                    continue;
                }
                if (full || pace.isFull()) {
                    full = true;
                    clock.postpone(chunk);
                } else if (clock.expireAt(chunk, task)) {
                    clock.remove(chunk); // as it does with these
                }
            }
        }
        if (full) {
            pace.goesOn(regionKey);
        }
    }

    /** What runs out for the chunk in this tick does so in the next one. */
    private void postpone(final long chunk) {
        for (final Ticket<?> ticket : this.due.get(chunk)) {
            if (ticket.weft$expires() && ticket.weft$end() <= this.time) {
                ticket.moonrise$setRemoveDelay(1L);
                ticket.weft$countdown = 1L;
                this.enter(ticket, chunk);
            }
        }
    }

    /** @return whether the chunk has no ticket with a limit any more, so that it has to go */
    private boolean expireAt(final long chunk, final Due task) {
        if (!this.containsKey(chunk)) {
            return false; // all of its tickets with a limit were gone before
        }
        final int gone = task.expire(chunk, this.due.get(chunk));
        if (gone == 0) {
            return false;
        }
        final int left = this.get(chunk) - gone;
        if (left == 0) {
            return true;
        }
        this.put(chunk, left);
        return false;
    }

    /** Where in the table a chunk of the region is, which is not 0. */
    private int place(final long chunk) {
        int place = (int)HashCommon.mix(chunk) & this.mask;
        while (this.key[place] != chunk) {
            place = place + 1 & this.mask;
        }
        return place;
    }

    /**
     * Empties a place as the iterator of the map does. Unlike {@link #remove} that never makes the table smaller.
     *
     * @param moved chunks that have come from the beginning of the table to its end, or null
     */
    @Nullable
    private LongArrayList shift(int place, @Nullable LongArrayList moved) {
        final long[] key = this.key;
        while (true) {
            final int empty = place;
            long next;
            while (true) {
                place = place + 1 & this.mask;
                next = key[place];
                if (next == 0L) {
                    key[empty] = 0L;
                    return moved;
                }
                final int wanted = (int)HashCommon.mix(next) & this.mask;
                if (empty <= place ? empty >= wanted || wanted > place : empty >= wanted && wanted > place) {
                    break;
                }
            }
            if (place < empty) {
                if (moved == null) {
                    moved = new LongArrayList(2);
                }
                moved.add(next);
            }
            key[empty] = next;
            this.value[empty] = this.value[place];
        }
    }

    /** As the iterator of the map visits them: from the last place of its table to the first. */
    private void sort(final long[] chunks) {
        if (chunks.length < 2) {
            return;
        }
        final long[] places = new long[chunks.length];
        for (int i = 0; i < chunks.length; ++i) {
            final int place = chunks[i] == 0L ? this.n : this.containsKey(chunks[i]) ? this.place(chunks[i]) : -1;
            places[i] = (long)(this.n - place) << 32 | i;
        }
        java.util.Arrays.sort(places);
        final long[] before = chunks.clone();
        for (int i = 0; i < chunks.length; ++i) {
            chunks[i] = before[(int)places[i]];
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
