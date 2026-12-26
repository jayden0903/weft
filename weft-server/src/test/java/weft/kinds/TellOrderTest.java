package weft.kinds;

import ca.spottedleaf.moonrise.patches.chunk_system.player.LoaderPeer;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the rest of the server hears of a chunk that the helper has found for a player: nothing before the player gets it. The entities in it are only shown to him after that. */
class TellOrderTest {

    private static final long TICK = 50_000_000L;

    @BeforeAll
    static void bootstrap() {
        ServedForTest.bootstrap();
    }

    private interface Then {

        void go(LoaderPeer peer, LongOpenHashSet untold, long next);
    }

    /** Until the helper has found chunks for him. */
    private static void untilFound(final Then then) {
        ServedForTest.run(() -> {
            ServedForTest.rates(100.0, -1.0, 75.0);
            final long base = 1_000L * TICK;
            final LoaderPeer peer = new LoaderPeer(3, new ChunkPos(0, 0), chunk -> base, chunk -> base);
            peer.add(base);
            long next = base;
            for (int i = 0; i < 40; ++i) {
                next += TICK;
                peer.now = next - 1_000_000L;
                final LongOpenHashSet before = new LongOpenHashSet(peer.sent());
                ServedForTest.ahead(peer, next, true);
                assertEquals(before, peer.sent());
                final LongOpenHashSet untold = new LongOpenHashSet();
                for (int x = -5; x <= 5; ++x) {
                    for (int z = -5; z <= 5; ++z) {
                        final long chunk = ChunkPos.asLong(x, z);
                        if (peer.loader.weft$isUntold(chunk)) {
                            assertFalse(peer.sent().contains(chunk));
                            untold.add(chunk);
                        }
                    }
                }
                if (!untold.isEmpty()) {
                    then.go(peer, untold, next);
                    return;
                }
                peer.now = next;
                peer.tickServed();
            }
            throw new AssertionError("never a chunk");
        });
    }

    private static void assertNoneUntold(final LoaderPeer peer, final LongOpenHashSet chunks) {
        chunks.forEach((final long chunk) -> assertFalse(peer.loader.weft$isUntold(chunk)));
    }

    private static void assertNoneSent(final LoaderPeer peer, final LongOpenHashSet chunks) {
        chunks.forEach((final long chunk) -> assertFalse(peer.sent().contains(chunk)));
    }

    @Test
    void theTickTellsHim() {
        untilFound((peer, untold, next) -> {
            peer.now = next;
            peer.tickServed();
            assertTrue(peer.sent().containsAll(untold));
            assertNoneUntold(peer, untold);
        });
    }

    /** For somebody who crosses a border before the tick it never happened, and the tick finds them again. */
    @Test
    void anotherChunkBeforeTheTick() {
        untilFound((peer, untold, next) -> {
            peer.move(new ChunkPos(1, 0));
            assertNoneUntold(peer, untold);
            assertFalse(peer.loader.weft$isDone());
            assertNoneSent(peer, untold);
            peer.now = next;
            assertFalse(peer.tickServed());
            for (int i = 0; i < 60; ++i) {
                peer.now += TICK;
                peer.tick();
            }
            untold.forEach((final long chunk) -> assertTrue(peer.sent().contains(chunk) || ChunkPos.getX(chunk) < -1));
        });
    }

    @Test
    void whoLeavesDoesNotGetThem() {
        untilFound((peer, untold, next) -> {
            peer.remove();
            assertNoneUntold(peer, untold);
            assertTrue(peer.sent().isEmpty());
        });
    }
}
