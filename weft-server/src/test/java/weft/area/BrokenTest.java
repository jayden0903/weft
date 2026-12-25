package weft.area;

import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.WaitsHere;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import weft.entity.Unsafely;
import weft.lane.HandOver;
import weft.lane.Lane;
import weft.team.Team;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Something fails where nothing should. The server may lose its threads then, but nobody waits for ever and nothing gets lost. */
class BrokenTest {

    @FunctionalInterface
    private interface Task {
        void run() throws Exception;
    }

    private static void onMain(final Task task) throws InterruptedException {
        assumeTrue(Areas.ENABLED, "needs -Dweft.areas=true");
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread main = new TickThread(() -> {
            try {
                task.run();
            } catch (final Throwable thrown) {
                failure.set(thrown);
            } finally {
                Crew.withdraw();
                Areas.end();
                Crew.stop();
            }
        }, "test main");
        main.setDaemon(true);
        main.start();
        main.join(60_000L);
        assertFalse(main.isAlive(), "it hangs");
        assertNull(failure.get(), () -> failure.get() + " " + List.of(failure.get().getStackTrace()));
    }

    @AfterEach
    void forget() {
        OneThread.forget();
    }

    /** What a work does not catch itself. */
    @Test
    void aThreadThatFailsGoesOn() throws InterruptedException {
        onMain(() -> {
            Crew.start(1);
            final AtomicInteger begun = new AtomicInteger();
            Crew.publish(new Work() {
                @Override
                protected void work() {
                    if (Crew.slot() == 1) {
                        begun.incrementAndGet();
                        throw new StackOverflowError("on purpose");
                    }
                }
            }, 1);
            for (final long start = System.nanoTime(); begun.get() == 0 && System.nanoTime() - start < 5_000_000_000L; ) {
                Thread.onSpinWait();
            }
            Thread.sleep(100L);
            Crew.withdraw();
            assertEquals(1, begun.get(), "a work that fails is not tried again");
            final CountDownLatch done = new CountDownLatch(1);
            assertTrue(Crew.send(done::countDown));
            assertTrue(done.await(5L, TimeUnit.SECONDS), "it said that somebody does it, and nobody has");
        });
    }

    /** Two call, and before the task of the first one begins something fails on the server thread. */
    @Test
    void whoCallsGetsAnAnswer() throws InterruptedException {
        onMain(() -> {
            Crew.start(2);
            Areas.begin(true);
            final Team team = Mockito.mock(Team.class);
            Mockito.doThrow(new StackOverflowError("on purpose")).when(team).beforeCall(Mockito.any(), Mockito.anyBoolean());
            final Area[] areas = {new Area(null, 0, false), new Area(null, 1, false)};
            final Throwable[] thrown = new Throwable[2];
            final AtomicInteger ran = new AtomicInteger();
            final AtomicInteger next = new AtomicInteger();
            final AtomicInteger done = new AtomicInteger();
            areas[0].team = team;
            Crew.publish(new Work() {
                @Override
                protected void work() {
                    final Here here = Here.now();
                    for (int i; Crew.slot() != 0 && (i = next.getAndIncrement()) < 2; ) {
                        here.enter(areas[i]);
                        try {
                            Lane.call(here, ran::incrementAndGet);
                        } catch (final Throwable failure) {
                            thrown[i] = failure;
                        } finally {
                            here.leave();
                            done.incrementAndGet();
                        }
                    }
                }
            }, 2);
            Thread.sleep(300L); // both stand there
            final Here here = Here.now();
            for (final long start = System.nanoTime(); done.get() != 2 && System.nanoTime() - start < 5_000_000_000L; ) {
                try { // as whoever waits for the areas
                    Lane.serve();
                } catch (final Throwable ignored) {
                }
            }
            assertEquals(2, done.get(), "somebody waits for an answer that never comes");
            assertInstanceOf(StackOverflowError.class, thrown[0]);
            assertNull(thrown[1]);
            assertEquals(1, ran.get());
            assertNull(here.area);
            assertFalse(Lane.isInListeners());
        });
    }

    /** An error is no exception: Paper stops then. Here the server goes on with one thread, and has to do what the players have sent. */
    @Test
    void thePacketsBehindOneThatFailsAreLeft() throws InterruptedException {
        onMain(() -> {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            final ServerLevel level = Mockito.mock(ServerLevel.class);
            final AreaMap map = Mockito.mock(AreaMap.class);
            Unsafely.set(AreaMap.class, "slate", map, Mockito.mock(Slate.class));
            Unsafely.set(ServerLevel.class, "weft$areas", level, map);
            final Area area = new Area(null, 0, false);
            Unsafely.set(Area.class, "level", area, level);
            final ServerPlayer player = Mockito.mock(ServerPlayer.class);
            player.weft$area = area;
            final ServerGamePacketListenerImpl listener = Mockito.mock(ServerGamePacketListenerImpl.class);
            Unsafely.set(ServerGamePacketListenerImpl.class, "weft$packets", listener, new ConcurrentLinkedQueue<>());
            listener.player = player;
            final List<Integer> ran = new ArrayList<>();
            final List<TickTask> tasks = new ArrayList<>();
            for (int i = 0; i < 5; ++i) {
                final int packet = i;
                tasks.add(new TickTask(0, new PacketRound.Queued(listener, true, () -> {
                    ran.add(packet);
                    if (packet == 1) {
                        throw new StackOverflowError("on purpose");
                    }
                })));
            }
            area.packets.addAll(tasks);
            Crew.start(0);
            final Method handle = PacketRound.class.getDeclaredMethod("handle", Here.class, Area.class);
            handle.setAccessible(true);
            try {
                handle.invoke(null, Here.now(), area);
            } catch (final java.lang.reflect.InvocationTargetException failure) {
                assertInstanceOf(StackOverflowError.class, failure.getCause());
            }
            HandOver.endAreas();
            assertEquals(List.of(0, 1), ran);
            assertEquals(tasks.subList(2, 5), area.leftPackets, "they were in the queue of the server thread, and are nowhere any more");
            assertTrue(area.packets.isEmpty());
        });
    }

    /** Land that takes long is no reason to give the threads up. If nobody makes it, it is. */
    @Test
    void theServerThreadMayWaitForAChunk() throws Exception {
        final AtomicBoolean over = new AtomicBoolean();
        final AtomicBoolean works = new AtomicBoolean(true);
        final Thread server = new Thread(() -> WaitsHere.until(over), "waits for a chunk");
        final Thread worker = new Thread(() -> {
            while (works.get()) {
                Thread.onSpinWait();
            }
            while (!over.get()) {
                LockSupport.parkNanos(1_000_000L);
            }
        }, "Test Common Worker #0");
        server.setDaemon(true);
        worker.setDaemon(true);
        server.start();
        worker.start();
        try {
            final Method waits = Standstill.class.getDeclaredMethod("waits", Thread.class, boolean.class);
            waits.setAccessible(true);
            Thread.sleep(200L);
            assertEquals(false, waits.invoke(null, server, true), "a worker is at it");
            assertEquals(true, waits.invoke(null, server, false), "an area thread never waits for one itself");
            works.set(false);
            Thread.sleep(200L);
            assertEquals(true, waits.invoke(null, server, true), "nobody makes it");
        } finally {
            over.set(true);
            LockSupport.unpark(server);
        }
    }
}
