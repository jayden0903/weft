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

    /**
     * Many chunks of one region, against Paper's loop over a map of its own: the chunks of a tick come in the same order, and what is left stays in the same order too. That order decides
     * in which order chunks lose their level and are unloaded.
     */
    @Test
    void chunksComeInTheOrderOfPapersLoop() {
        int together = 0, shorter = 0;
        for (long seed = 0; seed < 60; ++seed) {
            final SplittableRandom random = new SplittableRandom(seed);
            final Long2IntOpenHashMap section = TicketClock.create();
            final Long2IntOpenHashMap paper = new Long2IntOpenHashMap();
            final Map<Long, SortedArraySet<Ticket<?>>> tickets = new HashMap<>();
            final Map<Long, Map<Integer, Long>> countdown = new HashMap<>();
            final ExpiryPace pace = new ExpiryPace();
            for (int tick = 0; tick < 600; ++tick) {
                for (int i = random.nextInt(12) == 0 ? random.nextInt(1, 60) : 0; i > 0; --i) {
                    final long chunk = random.nextInt(16) | (long) random.nextInt(16) << 32; // with 0, which the map treats differently
                    final int key = random.nextInt(3);
                    if (countdown.computeIfAbsent(chunk, c -> new HashMap<>()).containsKey(key)) {
                        continue;
                    }
                    final long delay = random.nextInt(4) == 0 ? 1 + random.nextInt(90) : 20 + 20 * random.nextInt(3);
                    final Ticket<Integer> ticket = new Ticket<>(TYPE, 33, key);
                    ticket.moonrise$setRemoveDelay(delay);
                    tickets.computeIfAbsent(chunk, c -> SortedArraySet.create(4)).add(ticket);
                    section.addTo(chunk, 1);
                    paper.addTo(chunk, 1);
                    TicketClock.add(section, ticket, chunk);
                    countdown.get(chunk).put(key, delay);
                }
                final List<Long> expected = new java.util.ArrayList<>();
                for (final Iterator<it.unimi.dsi.fastutil.longs.Long2IntMap.Entry> iterator = paper.long2IntEntrySet().fastIterator(); iterator.hasNext();) {
                    final it.unimi.dsi.fastutil.longs.Long2IntMap.Entry entry = iterator.next();
                    final Map<Integer, Long> left = countdown.get(entry.getLongKey());
                    final int before = left.size();
                    left.replaceAll((key, delay) -> delay - 1L);
                    left.values().removeIf(delay -> delay <= 0L);
                    if (left.size() == before) {
                        continue;
                    }
                    expected.add(entry.getLongKey());
                    if (left.isEmpty()) {
                        iterator.remove();
                    } else {
                        entry.setValue(left.size());
                    }
                }
                final Predicate<Ticket<?>> expired = TicketClock.tick(section, null, null);
                final List<Long> visited = new java.util.ArrayList<>();
                if (expired != null) {
                    if (!TicketClock.isShort(section, expired, pace)) {
                        // as the server does then
                        for (final Iterator<it.unimi.dsi.fastutil.longs.Long2IntMap.Entry> iterator = section.long2IntEntrySet().fastIterator(); iterator.hasNext();) {
                            final it.unimi.dsi.fastutil.longs.Long2IntMap.Entry entry = iterator.next();
                            final long chunk = entry.getLongKey();
                            final int gone = TicketClock.expire(section, TicketClock.due(section, expired, chunk), tickets.get(chunk));
                            if (gone != 0) {
                                visited.add(chunk);
                                if (entry.getIntValue() == gone) {
                                    iterator.remove();
                                } else {
                                    entry.setValue(entry.getIntValue() - gone);
                                }
                            }
                        }
                    } else {
                        ++shorter;
                        TicketClock.forEachDue(section, 0L, pace, (chunk, due) -> {
                            visited.add(chunk);
                            return TicketClock.expire(section, due, tickets.get(chunk));
                        });
                    }
                }
                together += expected.size() > 1 ? 1 : 0;
                final String where = "seed " + seed + ", tick " + tick;
                assertEquals(expected, visited, where);
                assertEquals(List.copyOf(paper.keySet()), List.copyOf(section.keySet()), where);
                assertEquals(paper, section, where);
            }
        }
        assertTrue(together > 500 && shorter > 500, together + " ticks with several chunks, " + shorter + " by the short way");
    }

    /** Three regions whose chunks all run out in one tick, and one ticket that does so later: not more than allowed in a tick, in Paper's order, nothing twice and nothing forgotten. */
    @Test
    void tooManyChunksTakeSeveralTicks() {
        final int each = 2000;
        final Map<Long, Long2IntOpenHashMap> regions = new java.util.LinkedHashMap<>();
        final Map<Long, SortedArraySet<Ticket<?>>> tickets = new HashMap<>();
        for (long region = 1; region <= 3; ++region) {
            final Long2IntOpenHashMap section = TicketClock.create();
            org.junit.jupiter.api.Assumptions.assumeTrue(section instanceof TicketClock);
            for (int i = 0; i < each; ++i) {
                final long chunk = region << 32 | i;
                final Ticket<Integer> ticket = new Ticket<>(TYPE, 33, 0);
                ticket.moonrise$setRemoveDelay(i == 5 ? 4 : 3);
                tickets.computeIfAbsent(chunk, c -> SortedArraySet.create(4)).add(ticket);
                section.addTo(chunk, 1);
                TicketClock.add(section, ticket, chunk);
            }
            regions.put(region, section);
        }
        final List<Long> paper = new java.util.ArrayList<>();
        regions.values().forEach(section -> section.keySet().forEach((long chunk) -> paper.add(chunk)));
        final List<Long> gone = new java.util.ArrayList<>();
        final ExpiryPace pace = new ExpiryPace();
        int most = 0, ticks = 0;
        for (int tick = 1; tick < 40; ++tick) {
            final int before = gone.size();
            for (final java.util.PrimitiveIterator.OfLong iterator = pace.regions(regions.keySet().stream().mapToLong(Long::longValue).iterator()); iterator.hasNext();) {
                final long region = iterator.nextLong();
                if (pace.postpones(region)) {
                    continue;
                }
                final Long2IntOpenHashMap section = regions.get(region);
                final Predicate<Ticket<?>> expired = TicketClock.tick(section, null, null);
                if (expired == null || section.isEmpty()) {
                    continue;
                }
                assertTrue(TicketClock.isShort(section, expired, pace) || gone.size() - before + section.size() <= 1200, "Paper's loop, which can not stop");
                TicketClock.forEachDue(section, region, pace, (chunk, due) -> {
                    final int count = TicketClock.expire(section, due, tickets.get(chunk));
                    if (count != 0) {
                        gone.add(chunk);
                        pace.count();
                    }
                    return count;
                });
            }
            assertTrue(tick >= 3 || gone.isEmpty(), "too early");
            most = Math.max(most, gone.size() - before);
            ticks += gone.size() > before ? 1 : 0;
        }
        assertEquals(3 * each, gone.size());
        assertEquals(3 * each, new java.util.HashSet<>(gone).size());
        assertTrue(most <= 1200 && ticks >= 5, most + " in a tick, " + ticks + " ticks");
        for (final List<Long> list : List.of(paper, gone)) {
            list.removeIf(chunk -> (chunk & 0xFFFFFFFFL) == 5L); // they come a tick later, somewhere among the others
        }
        assertEquals(paper, gone);
        regions.values().forEach(section -> assertTrue(section.isEmpty()));
    }
}
