package weft.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.Predicate;
import net.minecraft.server.level.Ticket;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.SortedArraySet;
import org.junit.jupiter.api.Test;

/** One section of the chunk system with the steps of ChunkHolderManager, against Paper's countdown, which the verify mode does not keep. */
class TicketClockTest {

    private static final TicketType<Integer> TYPE = TicketType.create("test", Integer::compare);
    private static final long CHUNK = 7L;
    private static final int[] DELAYS = {1, 1, 2, 5, 40, 100, 300};

    @Test
    void ticketsRunOutInTheSameTick() {
        for (long seed = 0; seed < 20; ++seed) {
            final SplittableRandom random = new SplittableRandom(seed);
            final Long2IntOpenHashMap section = TicketClock.create();
            final SortedArraySet<Ticket<?>> tickets = SortedArraySet.create(4);
            final Map<Integer, Long> countdown = new HashMap<>();
            int visits = 0;
            for (int tick = 0; tick < 5000; ++tick) {
                for (int i = random.nextInt(40) == 0 ? random.nextInt(4) : 0; i > 0; --i) {
                    final int key = random.nextInt(8);
                    final long delay = DELAYS[random.nextInt(DELAYS.length)];
                    final Ticket<Integer> ticket = new Ticket<>(TYPE, 33, key);
                    ticket.moonrise$setRemoveDelay(delay);
                    tickets.moonrise$replace(ticket); // a new one, or a longer or shorter time for the same
                    TicketClock.add(section, ticket, CHUNK);
                    countdown.put(key, delay);
                }
                if (random.nextInt(60) == 0) {
                    final int key = random.nextInt(8);
                    tickets.moonrise$removeAndGet(new Ticket<>(TYPE, 33, key));
                    countdown.remove(key);
                }
                final Predicate<Ticket<?>> expired = TicketClock.tick(section, null, null);
                if (expired != null) {
                    ++visits;
                    final List<Ticket<?>> due = TicketClock.due(section, expired, CHUNK);
                    if (due == null) { // the switch is off, or was a moment ago
                        tickets.removeIf(expired);
                    } else {
                        TicketClock.expire(section, due, tickets);
                    }
                }
                for (final Iterator<Map.Entry<Integer, Long>> iterator = countdown.entrySet().iterator(); iterator.hasNext();) {
                    final Map.Entry<Integer, Long> entry = iterator.next();
                    entry.setValue(entry.getValue() - 1L);
                    if (entry.getValue() <= 0L) {
                        iterator.remove();
                    }
                }
                final Map<Integer, Long> left = new HashMap<>();
                for (final Ticket<?> ticket : tickets) {
                    left.put((Integer) ticket.key, ticket.moonrise$getRemoveDelay());
                }
                assertEquals(countdown, left, "seed " + seed + ", tick " + tick);
            }
            assertTrue(visits > 20 && visits < 1500, visits + " visits in 5000 ticks");
        }
    }
}
