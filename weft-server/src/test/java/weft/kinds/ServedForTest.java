package weft.kinds;

import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.player.LoaderPeer;
import io.papermc.paper.configuration.GlobalConfiguration;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.lang.reflect.Field;
import java.util.Random;
import java.util.function.LongUnaryOperator;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Turns of the server's own chunk loader ahead of the tick, next to one that has them all in the tick. Nothing may come later than there. */
class ServedForTest {

    private static final long TICK = 50_000_000L;
    private static final long MILLI = 1_000_000L;
    private static final int RUNS = Integer.getInteger("weft.test.runs", 480);

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** Paper's settings, and what they were before. Other tests make their own, and only if there are none. */
    private static GlobalConfiguration configure(final GlobalConfiguration configuration) {
        try {
            final Field instance = GlobalConfiguration.class.getDeclaredField("instance");
            instance.setAccessible(true);
            final GlobalConfiguration before = (GlobalConfiguration) instance.get(null);
            instance.set(null, configuration);
            return before;
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** On a tick thread, with nobody there who gets the packets. */
    static void run(final Runnable test) {
        final GlobalConfiguration configuration = new GlobalConfiguration();
        configuration.chunkLoadingBasic = configuration.new ChunkLoadingBasic();
        configuration.chunkLoadingAdvanced = configuration.new ChunkLoadingAdvanced();
        final GlobalConfiguration before = configure(configuration);
        try {
            runOnTickThread(test);
        } finally {
            configure(before);
        }
    }

    private static void runOnTickThread(final Runnable test) {
        final Throwable[] thrown = {null};
        final Thread thread = new TickThread(() -> {
            try (final MockedStatic<PlayerChunkSender> ignored = Mockito.mockStatic(PlayerChunkSender.class)) {
                test.run();
            } catch (final Throwable t) {
                thrown[0] = t;
            }
        }, "server thread of a test");
        thread.start();
        try {
            thread.join();
        } catch (final InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (thrown[0] != null) {
            throw new AssertionError(thrown[0]);
        }
    }

    static boolean ahead(final LoaderPeer peer, final long time, final boolean beside) {
        final LandAhead.Loader loader = peer.loader;
        if (!loader.weft$tryAhead()) {
            return false;
        }
        final boolean done = loader.weft$ahead(time, beside);
        if (done) {
            loader.weft$done();
            if (!beside) {
                loader.weft$tellAhead();
            }
        } else {
            loader.weft$giveBack();
        }
        return done;
    }

    static void rates(final double load, final double generate, final double send) {
        final GlobalConfiguration.ChunkLoadingBasic config = GlobalConfiguration.get().chunkLoadingBasic;
        config.playerMaxChunkLoadRate = load;
        config.playerMaxChunkGenerateRate = generate;
        config.playerMaxChunkSendRate = send;
    }

    /** A world whose chunks take their time, and two players who are the same. */
    private static final class Twins {

        final Random random;
        final boolean beside;
        /** A rate can be used up: then it may have gone to another chunk than with Paper, and it is the number that counts. */
        final boolean isLimited;
        final LoaderPeer paper;
        final LoaderPeer weft;
        long next = 1_000L * TICK;
        /** Whether he came into another chunk after his turn ahead. */
        boolean crossed;

        Twins(final int seed) {
            this.random = new Random(seed);
            this.beside = seed % 2 == 0;
            this.isLimited = seed % 3 != 1;
            switch (seed % 3) {
                case 0 -> rates(100.0, -1.0, 75.0); // the defaults
                case 1 -> rates(-1.0, -1.0, -1.0);
                default -> rates(40.0, 30.0, 35.0);
            }
            final long base = this.next;
            final long salt = this.random.nextLong();
            final boolean crowded = seed % 4 == 3; // somebody else has all the land already
            final LongUnaryOperator loadedAt = chunk -> crowded ? base : base + (mix(chunk ^ salt) >>> 1) % (600L * MILLI);
            final LongUnaryOperator fullAt = chunk -> {
                final long more = (mix(chunk + salt) >>> 1) % (700L * MILLI);
                return crowded ? base : (mix(chunk - salt) & 3L) == 0L ? loadedAt.applyAsLong(chunk) + more | 1L : loadedAt.applyAsLong(chunk) + more & ~1L;
            };
            this.paper = new LoaderPeer(3, new ChunkPos(0, 0), loadedAt, fullAt);
            this.weft = new LoaderPeer(3, new ChunkPos(0, 0), loadedAt, fullAt);
            this.paper.add(base);
            this.weft.add(base);
        }

        /** The pause before the next tick, and its beginning. Returns whether his turn was taken ahead. */
        boolean pause(final boolean ahead) {
            this.next += TICK + this.random.nextInt(20_000); // never on the point where a rate gives one more: there the last digit of a sum decides
            if (this.random.nextInt(6) == 0) {
                this.step(this.next - 30L * MILLI, this.random.nextBoolean());
            }
            if (this.random.nextInt(12) == 0) {
                this.paper.requested = this.weft.requested = 2 + this.random.nextInt(2);
            }
            boolean done = false;
            this.crossed = false;
            if (ahead) {
                this.weft.now = this.next - 2L * MILLI;
                final LongOpenHashSet before = new LongOpenHashSet(this.weft.sent());
                done = ahead(this.weft, this.next, this.beside);
                if (this.beside) {
                    assertEquals(before, this.weft.sent()); // the helper tells nobody
                }
            }
            if (this.random.nextInt(4) == 0) {
                this.step(this.next - MILLI, this.random.nextBoolean());
                this.crossed = done;
            }
            if (this.random.nextInt(16) == 0) {
                this.paper.requested = this.weft.requested = 5 - this.paper.requested; // he sees less far, or farther
                this.crossed = done;
            }
            this.paper.now = this.weft.now = this.next + this.random.nextInt(4) * 700_000L + this.random.nextInt(1000);
            return done;
        }

        private void step(final long now, final boolean isKnown) {
            final ChunkPos from = this.paper.position();
            final ChunkPos to = this.random.nextInt(8) == 0 ? new ChunkPos(from.x + 5, from.z - 2) : new ChunkPos(from.x + this.random.nextInt(3) - 1, from.z + this.random.nextInt(3) - 1);
            for (final LoaderPeer peer : new LoaderPeer[] {this.paper, this.weft}) {
                peer.now = now;
                if (isKnown) {
                    peer.move(to);
                } else {
                    peer.put(to);
                }
            }
        }
    }

    /** Both have had the same ticks, and then one of them has a turn ahead: after the next tick he has at least what the other one has. */
    @Test
    void nothingComesLater() {
        run(() -> {
            int served = 0;
            int ahead = 0;
            int crossed = 0;
            int fewer = 0;
            int more = 0;
            int paperSent = 0;
            int weftSent = 0;
            for (int seed = 0; seed < RUNS; ++seed) {
                final int number = seed;
                final Twins twins = new Twins(seed);
                for (int tick = twins.random.nextInt(24); tick > 0; --tick) {
                    twins.pause(false);
                    twins.paper.tick();
                    twins.weft.tick();
                    assertEquals(twins.paper.sent(), twins.weft.sent());
                }
                final boolean done = twins.pause(true);
                twins.paper.tick();
                final boolean isOver = twins.weft.tickServed();
                if (done) {
                    ++ahead;
                    if (isOver) {
                        ++served;
                    }
                }
                final LongOpenHashSet paper = twins.paper.sent();
                final LongOpenHashSet weft = twins.weft.sent();
                final boolean isSent = twins.isLimited ? weft.size() >= paper.size() : weft.containsAll(paper);
                final boolean isBegun = twins.isLimited ? twins.weft.begun.size() >= twins.paper.begun.size() : twins.weft.begun.containsAll(twins.paper.begun);
                if (twins.crossed) {
                    // Some chunks have taken a step before he crossed the border, so other ones are in the queues than with Paper. Which one of several that are equally far away comes first depends on that, and all behind it wait
                    ++crossed;
                    if (weft.size() < paper.size()) {
                        ++fewer;
                    } else if (weft.size() > paper.size()) {
                        ++more;
                    }
                    paperSent += paper.size();
                    weftSent += weft.size();
                    continue;
                }
                assertTrue(isSent, () -> "chunks come later in run " + number + ": " + late(paper, weft));
                assertTrue(isBegun, () -> "chunks are read later in run " + number + ": " + late(twins.paper.begun, twins.weft.begun));
            }
            System.out.println("ServedForTest: " + ahead + " turns ahead, " + served + " of them were enough, into another chunk after " + crossed + ": then fewer chunks than Paper " + fewer + ", more " + more + ", in all " + weftSent + " and " + paperSent);
            assertTrue(served > ahead / 4 && served < ahead, served + " of " + ahead);
            assertTrue(weftSent * 100L >= paperSent * 99L, weftSent + " and " + paperSent); // so it has to even out
        });
    }

    /** Whoever walks around and stands still in the end has all his chunks, whenever his turns were, and whoever leaves has none. */
    @Test
    void everythingComes() {
        run(() -> {
            for (int seed = 0; seed < 24; ++seed) {
                final Twins twins = new Twins(seed);
                for (int tick = 0; tick < 60; ++tick) {
                    twins.pause(twins.random.nextInt(8) != 0); // else the tick follows the last one at once
                    twins.paper.tick();
                    twins.weft.tickServed();
                }
                for (int tick = 0; tick < 100; ++tick) {
                    twins.next += TICK;
                    twins.weft.now = twins.next - 2L * MILLI;
                    ahead(twins.weft, twins.next, twins.beside);
                    twins.paper.now = twins.weft.now = twins.next;
                    twins.paper.tick();
                    twins.weft.tickServed();
                }
                assertTrue(twins.paper.sent().size() > (twins.paper.requested == 2 ? 20 : 40));
                assertEquals(twins.paper.sent(), twins.weft.sent());
                twins.step(twins.next + 10L * MILLI, true);
                twins.weft.now = twins.next + 40L * MILLI;
                ahead(twins.weft, twins.next + TICK, twins.beside);
                twins.weft.remove();
                assertTrue(twins.weft.sent().isEmpty());
                assertFalse(twins.weft.loader.weft$tryAhead()); // nobody works for him any more
            }
        });
    }

    /** He sees less far right after his turn ahead, so there is nothing left for him, and farther again a minute later: the limits per second are those of the whole time, and not of the moment before that turn. */
    @Test
    void theLimitsGoOnWhileNothingIsLeft() {
        run(() -> {
            rates(-1.0, -1.0, 30.0);
            final java.util.List<Integer> paper = afterAMinute(false, false);
            assertTrue(paper.getFirst() < 10 && paper.getFirst() > 0, paper.toString());
            assertEquals(paper, afterAMinute(true, false));
            assertEquals(paper, afterAMinute(true, true));
        });
    }

    private static java.util.List<Integer> afterAMinute(final boolean isAhead, final boolean beside) {
        final long base = 1_000L * TICK;
        final LoaderPeer peer = new LoaderPeer(8, new ChunkPos(0, 0), chunk -> base, chunk -> base);
        peer.add(base);
        long next = base;
        for (int tick = 0; tick < 150; ++tick) { // then all of them are read, and he still waits for some
            next += TICK;
            peer.now = next;
            peer.tick();
        }
        next += TICK;
        if (isAhead) {
            peer.now = next - 2L * MILLI;
            assertTrue(ahead(peer, next, beside));
        }
        peer.requested = 4;
        for (int tick = 0; tick < 1200; ++tick) {
            peer.now = next;
            peer.tickServed();
            next += TICK;
        }
        peer.requested = 8;
        final java.util.List<Integer> sent = new java.util.ArrayList<>();
        for (int tick = 0; tick < 8; ++tick) {
            final int before = peer.sent().size();
            peer.now = next;
            peer.tickServed();
            sent.add(peer.sent().size() - before);
            next += TICK;
        }
        return sent;
    }

    /** What went wrong on the helper comes out in the tick. A plugin that teleports the player meanwhile has nothing to do with it. */
    @Test
    void aFailureComesInTheTick() {
        run(() -> {
            rates(-1.0, -1.0, -1.0);
            final long base = System.nanoTime() + 100_000L * TICK; // the helper looks at the clock, and these ticks are still to come
            for (final boolean crosses : new boolean[] {false, true}) {
                final LoaderPeer peer = new LoaderPeer(3, new ChunkPos(0, 0), chunk -> base, chunk -> base);
                peer.add(base);
                peer.now = base + TICK;
                peer.tick();
                peer.now = base + 2L * TICK;
                peer.fails = true;
                final LandAhead.Round round = new LandAhead.Round(new LandAhead.Loader[] {peer.loader}, 1, base + 2L * TICK, TICK);
                LandAhead.open(round);
                LandAhead.through(round);
                peer.fails = false;
                if (crosses) {
                    peer.move(new ChunkPos(1, 0));
                    assertFalse(ahead(peer, base + 2L * TICK, true), "not once more before that");
                }
                LandAhead.close();
                assertThrows(IllegalStateException.class, peer::tickServed);
                for (int tick = 3; tick < 60; ++tick) { // and the server goes on
                    peer.now = base + tick * TICK;
                    peer.tickServed();
                }
                assertTrue(peer.sent().size() > 40, peer.sent().size() + " chunks");
                peer.move(new ChunkPos(2, 0));
                peer.remove();
                assertTrue(peer.sent().isEmpty());
            }
        });
    }

    private static String late(final LongOpenHashSet paper, final LongOpenHashSet weft) {
        final LongOpenHashSet late = new LongOpenHashSet(paper);
        late.removeAll(weft);
        final StringBuilder out = new StringBuilder(paper.size() + " and " + weft.size() + ", without");
        late.forEach((final long chunk) -> out.append(' ').append(new ChunkPos(chunk)));
        return out.toString();
    }

    private static long mix(final long value) {
        final long mixed = (value ^ value >>> 32) * 0xD6E8FEB86659FD93L;
        return (mixed ^ mixed >>> 32) * 0xD6E8FEB86659FD93L >>> 3 ^ mixed;
    }

    /** Everything is there and he has all of it but the last few: what the tick is asked for is only what is new. */
    @Test
    void theTickOnlyGoesOnIfSomethingIsNew() {
        run(() -> {
            rates(-1.0, -1.0, -1.0);
            final long base = 1_000L * TICK;
            final long[] late = {Long.MAX_VALUE >> 1};
            final long key = ChunkPos.asLong(1, 0);
            final LoaderPeer peer = new LoaderPeer(2, new ChunkPos(0, 0), chunk -> base, chunk -> chunk == key ? base + (late[0] & ~1L) : base);
            peer.add(base);
            long next = base;
            for (int i = 0; i < 30; ++i) { // so many at a time are read and generated
                next += TICK;
                peer.now = next;
                peer.tick();
            }
            assertFalse(peer.sent().contains(key));
            // nothing new
            next += TICK;
            peer.now = next - 2L * MILLI;
            assertTrue(ahead(peer, next, true));
            peer.now = next + MILLI;
            assertTrue(peer.tickServed());
            // it becomes full between the turn and the tick
            next += TICK;
            peer.now = next - 2L * MILLI;
            assertTrue(ahead(peer, next, true));
            late[0] = next - MILLI - base;
            peer.now = next + MILLI;
            assertFalse(peer.tickServed());
            assertTrue(peer.sent().contains(key));
            // ticks without a pause before them, and then he has everything
            for (int i = 0; i < 30; ++i) {
                next += TICK;
                peer.now = next;
                peer.tickServed();
            }
            next += TICK;
            peer.now = next - 2L * MILLI;
            assertFalse(ahead(peer, next, true));
        });
    }
}
