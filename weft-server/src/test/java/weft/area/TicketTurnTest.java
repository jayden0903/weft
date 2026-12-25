package weft.area;

import ca.spottedleaf.concurrentutil.lock.ReentrantAreaLock;
import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.level.ChunkSystemServerLevel;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkTaskScheduler;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import weft.entity.Unsafely;
import weft.world.TicketTurn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** While another thread writes tickets the main thread needs something of the chunk system itself, for the same part of the world. */
class TicketTurnTest {

    private static final long MANY_SECONDS = 20_000L;

    @BeforeAll
    static void start() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static ChunkHolderManager holders() throws ReflectiveOperationException {
        final ServerLevel level = Mockito.mock(ServerLevel.class);
        Mockito.when(((ChunkSystemServerLevel)level).moonrise$getRegionChunkShift()).thenReturn(6);
        final ChunkTaskScheduler scheduler = Mockito.mock(ChunkTaskScheduler.class);
        Mockito.when(scheduler.getChunkSystemLockShift()).thenReturn(6);
        Unsafely.set(ChunkTaskScheduler.class, "schedulingLockArea", scheduler, new ReentrantAreaLock(6));
        return new ChunkHolderManager(level, scheduler);
    }

    private static void neitherWaitsForTheOther(final Consumer<ChunkHolderManager> asked) throws InterruptedException, ReflectiveOperationException {
        final ChunkHolderManager holders = holders();
        final AtomicBoolean written = new AtomicBoolean();
        final AtomicReference<Throwable> thrown = new AtomicReference<>();
        final Thread main = new TickThread(() -> {
            try {
                Crew.start(1);
                Crew.keep(1);
                final CountDownLatch began = new CountDownLatch(1);
                TicketTurn.begin(null, holders, () -> {
                    began.countDown();
                    try {
                        Thread.sleep(200L); // until the main thread has what it takes before it asks
                    } catch (final InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                    holders.removeTicketAtLevel(TicketType.START, 3L, 33, Unit.INSTANCE); // there is none, but to know that takes the same lock
                    written.set(true);
                });
                began.await();
                try {
                    asked.accept(holders);
                } catch (final RuntimeException e) {
                    // there is no world behind it that could load anything, and that is what comes after the tickets
                }
                assertTrue(written.get(), "it did not wait for those that come first");
                TicketTurn.over();
                Crew.keep(0);
                Crew.stop();
            } catch (final Throwable t) {
                thrown.set(t);
            }
        }, "test main");
        main.setDaemon(true);
        main.start();
        main.join(MANY_SECONDS);
        assertFalse(main.isAlive(), "the two wait for each other");
        assertEquals(null, thrown.get());
    }

    @Test
    void entitiesOfAChunk() throws InterruptedException, ReflectiveOperationException {
        neitherWaitsForTheOther(holders -> holders.getOrCreateEntityChunk(5, 7, true));
    }

    @Test
    void pointsOfInterestOfAChunk() throws InterruptedException, ReflectiveOperationException {
        neitherWaitsForTheOther(holders -> holders.loadPoiChunk(5, 7));
    }

    @Test
    void pointsOfInterestOfManyChunks() throws InterruptedException, ReflectiveOperationException {
        neitherWaitsForTheOther(holders -> holders.weft$loadPoiChunks(List.of(new ChunkPos(5, 7), new ChunkPos(6, 7))));
    }

    @Test
    void pointsOfInterestForLater() throws InterruptedException, ReflectiveOperationException {
        neitherWaitsForTheOther(holders -> holders.weft$readPoiAhead(5, 7));
    }
}
