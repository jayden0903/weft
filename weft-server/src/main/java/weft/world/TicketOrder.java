package weft.world;

import java.util.Arrays;
import java.util.Comparator;
import net.minecraft.server.level.Ticket;
import net.minecraft.server.level.TicketType;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * Finds a ticket among those of its chunk. In a crowd each chunk has some for every player, and Paper's search goes from ticket to ticket, each somewhere else in memory. Here the set has a number for
 * each beside it: a smaller number means that the ticket comes before. Only tickets with the same number are compared as in Paper, and those of players have different ones.
 */
public final class TicketOrder {

    private static final Switch SWITCH = Switch.of("tickets.order", true);
    private static final int KEY_BITS = 26;
    private static final long MOST_KEYS = (1L << KEY_BITS) - 1L;
    private static final int HIGHEST_LEVEL = 63;

    private TicketOrder() {
    }

    /** @param type its keys are compared as numbers if {@link TicketType#weft$byNumber} is set. Of all others only the level and the type are known here */
    public static long of(final TicketType<?> type, final int level, final Object key) {
        final long number = type.weft$byNumber && key instanceof final Long id ? Math.clamp(id, 0L, MOST_KEYS) : 0L;
        return (long)Math.clamp(level, 0, HIGHEST_LEVEL) << 57 | (long)System.identityHashCode(type) << KEY_BITS | number;
    }

    /** Whether level, type and key are all in the number, none of them at the limit. Then a ticket with the same one is equal, and nobody has to look at it. */
    private static boolean isWhole(final long order) {
        final long number = order & MOST_KEYS;
        final long level = order >>> 57;
        return number != 0L && number != MOST_KEYS && level != 0L && level != HIGHEST_LEVEL;
    }

    /** As {@link Arrays#binarySearch(Object[], int, int, Object, Comparator)}. */
    public static <T> int find(final T[] tickets, final long[] orders, final int size, final T ticket, final Comparator<T> comparator) {
        if (!SWITCH.on()) {
            return Arrays.binarySearch(tickets, 0, size, ticket, comparator);
        }
        final int index = find(tickets, orders, size, ticket, ((Ticket<?>)ticket).weft$order, comparator);
        if (Weft.VERIFY) {
            Verify.check("tickets.order", index == Arrays.binarySearch(tickets, 0, size, ticket, comparator), () -> "another place for " + ticket);
        }
        return index;
    }

    private static <T> int find(final T[] tickets, final long[] orders, final int size, final T ticket, final long order, final Comparator<T> comparator) {
        int from = 0;
        for (int to = size; from < to; ) { // the first that is not before it
            final int middle = from + to >>> 1;
            if (orders[middle] < order) {
                from = middle + 1;
            } else {
                to = middle;
            }
        }
        if (from < size && orders[from] == order && isWhole(order)) {
            return from;
        }
        int end = from;
        while (end < size && orders[end] == order) {
            ++end;
        }
        return end == from ? -from - 1 : Arrays.binarySearch(tickets, from, end, ticket, comparator);
    }
}
