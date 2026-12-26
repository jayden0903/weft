package weft.kinds;

import java.util.Random;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The helper and the server thread go through the same players, round after round. */
class LandClaimTest {

    private static final int ROUNDS = Integer.getInteger("weft.test.rounds", 1_000_000);
    private static final int PLAYERS = 5;

    private static final class Player extends LandAhead.Loader {

        // not volatile, and written by both: if they ever had him at the same time or did not see what the other one wrote, the numbers would not fit
        private int inside;
        private int turns; // that count for the next tick
        private int ahead;
        private int clashes;
        private boolean refuses;

        private void enter() {
            if (++this.inside != 1) {
                ++this.clashes;
            }
        }

        private void leave() {
            if (--this.inside != 0) {
                ++this.clashes;
            }
        }

        @Override
        protected boolean weft$ahead(final long time, final boolean beside) {
            this.enter();
            final boolean takes = !this.refuses;
            if (takes) {
                ++this.turns;
                ++this.ahead;
            }
            this.leave();
            return takes;
        }

        @Override
        protected void weft$tellAhead() {
        }
    }

    private volatile LandAhead.Round shared;
    private volatile LandAhead.Round seen;
    private volatile Throwable thrown;

    @Test
    void everyPlayerHasHisTurnExactlyOnce() throws InterruptedException {
        final Player[] players = new Player[PLAYERS];
        for (int i = 0; i < PLAYERS; ++i) {
            players[i] = new Player();
        }
        final LandAhead.Round end = new LandAhead.Round(players, 0, 0L, 0L);
        final Thread helper = new Thread(() -> {
            try {
                for (LandAhead.Round last = null, now; (now = this.shared) != end; ) {
                    if (now == last) {
                        Thread.onSpinWait();
                        continue;
                    }
                    last = now;
                    this.seen = now;
                    LandAhead.through(now);
                }
            } catch (final Throwable t) {
                this.thrown = t;
            }
        }, "helper of the test");
        helper.start();
        final Random random = new Random(7L);
        int ahead = 0;
        int crossed = 0;
        int inTick = 0;
        for (int i = 0; i < ROUNDS; ++i) {
            for (final Player player : players) {
                player.refuses = (i & 15) == 3; // nobody has them now
            }
            final LandAhead.Round round = new LandAhead.Round(players, PLAYERS, 0L, 0L);
            this.shared = round; // sometimes it comes before the round is open, and does nothing
            LandAhead.open(round);
            while ((i & 3) != 0 && this.seen != round) { // in the others the tick follows at once
                Thread.onSpinWait();
            }
            for (final long until = System.nanoTime() + random.nextInt(4) * random.nextInt(400); System.nanoTime() < until; ) {
                Thread.onSpinWait();
            }
            if (random.nextInt(3) == 0) { // somebody comes into another chunk
                final Player player = players[random.nextInt(PLAYERS)];
                final int before = player.weft$hold();
                assertTrue(before == Claim.FREE || before == Claim.DONE);
                assertEquals(Claim.HELD, player.weft$hold());
                player.enter();
                assertEquals(before == Claim.DONE ? 1 : 0, player.turns);
                if (before == Claim.DONE) {
                    ++crossed;
                }
                player.turns = 0;
                player.leave();
                player.weft$letGo(); // the helper can come to him now
            }
            LandAhead.close();
            for (final Player player : players) {
                final boolean done = player.weft$takeDone();
                player.enter();
                if (done) {
                    ++ahead;
                } else {
                    ++player.turns;
                    ++inTick;
                }
                if (player.turns != 1) {
                    throw new AssertionError(player.turns + " turns in round " + i);
                }
                player.turns = 0;
                player.leave();
            }
        }
        this.shared = end;
        helper.join();
        assertNull(this.thrown);
        int all = 0;
        for (final Player player : players) {
            assertEquals(0, player.clashes);
            assertEquals(0, player.inside);
            all += player.ahead;
        }
        assertEquals(all, ahead + crossed);
        assertEquals(ROUNDS * PLAYERS, ahead + inTick);
        assertTrue(ROUNDS < 1000 || ahead > 0 && inTick > 0, ahead + " ahead, " + inTick + " in the tick");
        System.out.println("LandClaimTest: " + ahead + " turns ahead, " + inTick + " in the tick, " + crossed + " again because of another chunk");
    }

    @Test
    void aServerThatIsBehindIsNotWaitedFor() {
        final long tick = 50_000_000L;
        final long time = Long.MAX_VALUE - 10_000_000L; // the clock may begin anywhere
        final long next = LandAhead.nextLook(time, tick, time - 1_000_000L);
        assertTrue(next - time > 40_000_000L && next - time < tick, "shortly before the next tick");
        assertEquals(time + 8L * tick, LandAhead.nextLook(time, tick, time + 8L * tick), "the next tick begins when this one is over");
    }

    /** Whoever leaves keeps his loader held, and the helper goes past him. */
    @Test
    void whoIsHeldIsLeftAlone() {
        final Player player = new Player();
        assertEquals(Claim.FREE, player.weft$hold());
        final LandAhead.Round round = new LandAhead.Round(new LandAhead.Loader[] {player}, 1, 0L, 0L);
        LandAhead.open(round);
        LandAhead.through(round);
        LandAhead.close();
        assertEquals(0, player.ahead);
        player.weft$letGo();
        LandAhead.through(round); // the round is over
        assertEquals(0, player.ahead);
        LandAhead.open(round);
        LandAhead.through(round);
        assertEquals(1, player.ahead);
        LandAhead.through(round); // he is done
        assertEquals(1, player.ahead);
        LandAhead.close();
        assertTrue(player.weft$takeDone());
        assertTrue(!player.weft$takeDone());
    }

    /** Nobody closes the round before the tick: whoever runs the player waits instead of having him together with the helper. */
    @Test
    void nobodyHasHimTogetherWithTheHelper() throws InterruptedException {
        final Player player = new Player();
        assertTrue(player.weft$tryAhead());
        final Thread helper = new Thread(() -> {
            try {
                Thread.sleep(20L);
            } catch (final InterruptedException e) {
                this.thrown = e;
            }
            player.weft$ahead(0L, true);
            player.weft$done();
        }, "helper of the test");
        helper.start();
        assertTrue(player.weft$takeDone());
        assertEquals(1, player.turns);
        helper.join();
        assertNull(this.thrown);
        assertTrue(player.weft$tryHold(), "it is free");
    }

    /** What goes wrong for one player is his own, and the server thread hears of it. */
    @Test
    void aFailureIsKept() {
        final Player player = new Player();
        final LandAhead.Loader broken = new LandAhead.Loader() {
            @Override
            protected boolean weft$ahead(final long time, final boolean beside) {
                throw new IllegalStateException("of a test");
            }

            @Override
            protected void weft$tellAhead() {
            }
        };
        final LandAhead.Round round = new LandAhead.Round(new LandAhead.Loader[] {broken, player}, 2, 0L, 0L);
        LandAhead.open(round);
        LandAhead.through(round);
        LandAhead.close();
        assertTrue(broken.weft$isDone());
        assertEquals("of a test", broken.weft$failed.getMessage());
        assertEquals(1, player.ahead);
        assertNull(player.weft$failed);
    }
}
