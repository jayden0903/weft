package weft.area;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import weft.world.LoaderPass;
import weft.world.TicketTurn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Several threads give the tickets and the chunks of the same players in the order that one thread gives them. */
class LoaderPassTest {

    /** What a server would know afterwards. Not safe for several threads: they must never write at the same time. */
    private static final class World {

        final List<Integer> tickets = new ArrayList<>();
        final List<Integer> chunks = new ArrayList<>();
        /** Everything in one row, as far as one thread does it. */
        int alone;
    }

    private static final class Player implements LoaderPass.One {

        private final World world;
        private final int number;
        private final int kind;
        private final int amount;
        private final List<Integer> tickets = new ArrayList<>();
        private final List<Integer> chunks = new ArrayList<>();
        private int left;
        private int state;

        Player(final World world, final int number, final Random random, final int alone) {
            this.world = world;
            this.number = number;
            this.kind = random.nextInt(alone) == 0 ? 3 + random.nextInt(2) : random.nextInt(3);
            this.amount = 1 + random.nextInt(6);
            this.state = random.nextInt();
        }

        private void find(final List<Integer> into, final int what) {
            for (int i = 0; i < this.amount; ++i) {
                this.state = this.state * 31 + what;
                into.add(this.number << 16 | this.state & 0xFFFF);
            }
        }

        @Override
        public int weft$decide(final long time) {
            assertEquals(5L, time);
            if (this.kind == 0) {
                return 0;
            }
            if (this.kind == 4) {
                return LoaderPass.ITSELF;
            }
            this.find(this.tickets, 1);
            if (this.kind == 1) {
                return LoaderPass.TICKETS;
            }
            this.find(this.chunks, 2);
            if (this.kind == 2) {
                return LoaderPass.TICKETS | LoaderPass.CHUNKS;
            }
            this.left = 2;
            return LoaderPass.TICKETS | LoaderPass.CHUNKS | LoaderPass.UNFINISHED;
        }

        @Override
        public void weft$tellChunks() {
            this.world.chunks.addAll(this.chunks);
            this.chunks.clear();
        }

        @Override
        public void weft$writeTickets() {
            this.world.tickets.addAll(this.tickets);
            this.tickets.clear();
        }

        @Override
        public void weft$finishChunks() {
            this.weft$tellChunks();
            for (; this.left > 0; --this.left) {
                this.world.chunks.add(-this.number);
            }
            this.weft$writeTickets();
        }

        @Override
        public void weft$tickAlone(final long time) {
            TicketTurn.beforeTickets(null); // as a player who has gone into another chunk
            if (this.kind == 4) {
                ++this.world.alone;
                this.find(this.tickets, 3);
                this.find(this.chunks, 4);
                this.weft$tellChunks();
                this.weft$writeTickets();
                return;
            }
            final int what = this.weft$decide(time);
            if ((what & LoaderPass.UNFINISHED) != 0) {
                this.weft$finishChunks();
            } else {
                this.weft$tellChunks();
                this.weft$writeTickets();
            }
        }
    }

    /** The first numbers of small seeds are nearly the same, and the first boolean is always true. */
    private static Random random(final long seed) {
        return new Random(seed * 0x9E3779B97F4A7C15L);
    }

    private static List<Player> players(final World world, final long seed) {
        final Random random = random(seed);
        final int alone = random.nextBoolean() ? Integer.MAX_VALUE : 40;
        final List<Player> players = new ArrayList<>();
        for (int i = 0, count = 24 + random.nextInt(400); i < count; ++i) {
            players.add(random.nextInt(9) == 0 ? null : new Player(world, i + 1, random, alone));
        }
        return players;
    }

    @Test
    void theOrderIsThatOfOneThread() throws InterruptedException {
        onMain(() -> {
            for (final int threads : new int[] {1, 3, 7}) {
                Crew.start(threads);
                Crew.keep(threads);
                int unfinished = 0;
                int plain = 0;
                for (int round = 0; round < 4_000; ++round) {
                    final World expected = new World();
                    for (final Player player : players(expected, round)) {
                        if (player != null) {
                            player.weft$tickAlone(5L);
                        }
                    }
                    if (players(expected, round).stream().anyMatch(player -> player != null && player.kind == 3)) {
                        ++unfinished;
                    } else if (players(expected, round).stream().noneMatch(player -> player != null && player.kind == 4)) {
                        ++plain;
                    }
                    final World world = new World();
                    final Random random = random(-round);
                    if (random.nextBoolean()) { // tickets that run out, before the players
                        expected.tickets.addAll(0, List.of(-2, -3));
                        TicketTurn.begin(null, null, () -> {
                            world.tickets.add(-2);
                            world.tickets.add(-3);
                        });
                    }
                    final List<Player> players = players(world, round);
                    final LoaderPass pass = LoaderPass.open(null, null, players.size());
                    assertNotNull(pass);
                    final int[] along = new int[2]; // not volatile
                    LoaderPass.along(() -> ++along[0], true);
                    LoaderPass.along(() -> ++along[1], false);
                    assertTrue(pass.run(players.size(), players::get, 5L));
                    LoaderPass.endAlong();
                    assertEquals(1, along[0]);
                    assertEquals(1, along[1]);
                    if (random.nextInt(3) == 0) { // the main thread writes a ticket itself
                        TicketTurn.beforeTickets(null);
                        world.tickets.add(-1);
                        expected.tickets.add(-1);
                    }
                    TicketTurn.over();
                    assertEquals(expected.tickets, world.tickets);
                    assertEquals(expected.chunks, world.chunks);
                    assertEquals(expected.alone, world.alone);
                    TicketTurn.over(); // nothing
                }
                assertTrue(unfinished > 1_000 && plain > 1_000, unfinished + " and " + plain);
                Crew.keep(0);
                Crew.stop();
            }
        });
    }

    @Test
    void aFailureReachesTheMainThreadAndTheNextPassWorks() throws InterruptedException {
        onMain(() -> {
            Crew.start(3);
            Crew.keep(3);
            for (int round = 0; round < 300; ++round) {
                final World world = new World();
                final List<Player> players = players(world, round);
                final int broken = round % players.size();
                final LoaderPass pass = LoaderPass.open(null, null, players.size());
                assertThrows(IllegalStateException.class, () -> pass.run(players.size(), i -> {
                    if (i == broken) {
                        throw new IllegalStateException();
                    }
                    return players.get(i);
                }, 5L));
                assertNull(LoaderPass.open(null, null, 3)); // too few
                assertTrue(LoaderPass.open(null, null, 30).run(30, i -> null, 5L));
            }
            Crew.keep(0);
            Crew.stop();
        });
    }

    private static void onMain(final Runnable test) throws InterruptedException {
        final AtomicReference<Throwable> thrown = new AtomicReference<>();
        final Thread main = new ca.spottedleaf.moonrise.common.util.TickThread(() -> {
            try {
                test.run();
            } catch (final Throwable t) {
                thrown.set(t);
            }
        }, "test main");
        main.start();
        main.join(120_000L);
        assertFalse(main.isAlive(), "hangs");
        assertNull(thrown.get(), () -> thrown.get().toString());
    }
}
