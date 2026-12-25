package weft.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongComparator;
import it.unimi.dsi.fastutil.longs.LongHeapPriorityQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Arrays;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import org.junit.jupiter.api.Test;
import weft.entity.Unsafely;

/** What the chunk loader keeps for a player, against the collections of Paper. */
class LoaderTablesTest {

    @Test
    void queueGivesTheSameOrder() {
        final Random random = new Random(5L);
        final int[] center = new int[2];
        final NearestChunks.Distance distance = chunk -> Math.abs(CoordinateUtils.getChunkX(chunk) - center[0]) + Math.abs(CoordinateUtils.getChunkZ(chunk) - center[1]);
        final LongComparator comparator = (a, b) -> Integer.compare(distance.of(a), distance.of(b));
        final LongHeapPriorityQueue paper = new LongHeapPriorityQueue(comparator);
        final LongHeapPriorityQueue queue = NearestChunks.create(distance, comparator);
        assertTrue(queue instanceof NearestChunks);
        for (int round = 0; round < 300; ++round) {
            paper.clear();
            queue.clear();
            center[0] = random.nextInt(4000) - 2000;
            center[1] = random.nextInt(4000) - 2000;
            final int more = random.nextInt(4); // sometimes it only grows, sometimes it is nearly empty all the time
            for (int i = 0; i < 1500; ++i) {
                if (paper.isEmpty() || random.nextInt(4) <= more) {
                    final long chunk = CoordinateUtils.getChunkKey(center[0] + random.nextInt(25) - 12, center[1] + random.nextInt(25) - 12);
                    paper.enqueue(chunk);
                    queue.enqueue(chunk);
                } else {
                    assertEquals(paper.firstLong(), queue.firstLong());
                    assertEquals(paper.dequeueLong(), queue.dequeueLong());
                }
                assertEquals(paper.size(), queue.size());
            }
            while (!paper.isEmpty()) {
                assertEquals(paper.dequeueLong(), queue.dequeueLong());
            }
            assertTrue(queue.isEmpty());
        }
    }

    @Test
    void stagesAndSentChunksOfWhoeverWalks() {
        final Random random = new Random(7L);
        for (final int radius : new int[] {3, 12, 34}) {
            final Long2ByteOpenHashMap paper = new Long2ByteOpenHashMap();
            final Long2ByteOpenHashMap stages = LoaderStages.create();
            final LongOpenHashSet all = new LongOpenHashSet();
            final SentChunks sent = new SentChunks();
            int centerX = -5;
            int centerZ = 60;
            for (int step = 0; step < 150; ++step) {
                final int oldX = centerX;
                final int oldZ = centerZ;
                final int far = random.nextInt(20) == 0 ? 500 : 1;
                centerX += random.nextInt(2 * far + 1) - far;
                centerZ += random.nextInt(2 * far + 1) - far;
                for (int x = oldX - radius; x <= oldX + radius; ++x) {
                    for (int z = oldZ - radius; z <= oldZ + radius; ++z) {
                        if (Math.max(Math.abs(x - centerX), Math.abs(z - centerZ)) > radius) {
                            final long chunk = CoordinateUtils.getChunkKey(x, z);
                            assertEquals(paper.remove(chunk), stages.remove(chunk));
                            all.remove(chunk);
                            sent.remove(x, z);
                        }
                    }
                }
                for (int i = 0; i < 400; ++i) {
                    final int x = centerX + random.nextInt(2 * radius + 1) - radius;
                    final int z = centerZ + random.nextInt(2 * radius + 1) - radius;
                    final long chunk = CoordinateUtils.getChunkKey(x, z);
                    final byte stage = (byte)(1 + random.nextInt(5));
                    final byte next = (byte)(1 + random.nextInt(5));
                    switch (random.nextInt(4)) {
                        case 0 -> assertEquals(paper.put(chunk, stage), stages.put(chunk, stage));
                        case 1 -> assertEquals(paper.replace(chunk, stage, next), stages.replace(chunk, stage, next));
                        case 2 -> {
                            all.add(chunk);
                            sent.add(x, z);
                        }
                        default -> assertEquals(paper.get(chunk), stages.get(chunk));
                    }
                    final int otherX = centerX + random.nextInt(301) - 150;
                    final int otherZ = centerZ + random.nextInt(301) - 150;
                    final long other = CoordinateUtils.getChunkKey(otherX, otherZ);
                    assertEquals(all.contains(other), sent.contains(all, other, otherX, otherZ, centerX, centerZ));
                }
            }
        }
        assertTrue(!new SentChunks().contains(new LongOpenHashSet(), 0L, 0, 0, Integer.MIN_VALUE, Integer.MIN_VALUE));
    }

    @Test
    void playersInTheSameOrder() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final Random random = new Random(9L);
        final ServerPlayer[] players = new ServerPlayer[90];
        for (int i = 0; i < players.length; ++i) {
            players[i] = Unsafely.allocate(ServerPlayer.class);
        }
        final ReferenceList<ServerPlayer> paper = new ReferenceList<>(new ServerPlayer[0]);
        final SentPlayers sent = new SentPlayers();
        for (int i = 0; i < 40_000; ++i) {
            final ServerPlayer player = players[random.nextInt(players.length)];
            if (paper.contains(player)) {
                assertTrue(sent.contains(player));
                assertEquals(paper.remove(player), sent.remove(player));
            } else {
                assertTrue(!sent.contains(player) && !sent.remove(player));
                assertEquals(paper.add(player), sent.add(player));
            }
            assertTrue(Arrays.equals(paper.getRawDataUnchecked(), 0, paper.size(), sent.raw(), 0, sent.size()));
        }
    }
}
