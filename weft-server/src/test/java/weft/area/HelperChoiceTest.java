package weft.area;

import java.util.function.IntToDoubleFunction;
import org.junit.jupiter.api.Test;
import weft.area.HelperChoice.Cost;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HelperChoiceTest {

    private static final double MS = 1.0E6;
    private static final int[] NUMBERS = {0, 1, 3, 5};

    /** What a server does in so many ticks. */
    private static final class Server {
        final HelperChoice choice = new HelperChoice(NUMBERS, 3, 150, 19_200, false);
        IntToDoubleFunction tick;
        double price = 2.0;
        double waits;
        int trials;
        double longest;
        boolean calm = true;

        Server(final IntToDoubleFunction tick) {
            this.tick = tick;
        }

        Cost cost(final int helpers) {
            return new Cost(this.tick.applyAsDouble(helpers) * MS, (20.0 + this.price * (this.tick.applyAsDouble(0) - this.tick.applyAsDouble(helpers))) * MS, 10_000.0 + this.waits * helpers, 0.0);
        }

        Server run(final int ticks) {
            for (int i = 1; i <= ticks; ++i) {
                final double now = this.tick.applyAsDouble(this.choice.helpers()) * MS;
                if (i % 20 == 0) {
                    this.choice.cycle(now, true, this.calm, false);
                }
                final int next = this.choice.next(now, true, this.calm);
                if (next >= 0) {
                    ++this.trials;
                    this.longest = Math.max(this.longest, this.tick.applyAsDouble(next));
                    final double faster = this.tick.applyAsDouble(this.choice.chosen()) / this.tick.applyAsDouble(next);
                    this.choice.paid((this.tick.applyAsDouble(next) - this.tick.applyAsDouble(this.choice.chosen())) * MS * 44);
                    this.choice.answer(next, faster, next > this.choice.chosen() == faster > 1.0 ? 20 : 0, this.cost(this.choice.chosen()), this.cost(next), this.calm);
                }
            }
            return this;
        }
    }

    @Test
    void playersFarApartGetWhatHelpsThem() {
        final Server server = new Server(helpers -> 60.0 / (1.0 + 0.75 * helpers)).run(72_000);
        assertEquals(5, server.choice.chosen());
        assertEquals(5, server.choice.helpers());
        assertTrue(server.trials < 40, server.trials + " trials in an hour");
        assertTrue(server.longest < 45.0, "nobody tries it without threads: " + server.longest);
    }

    @Test
    void aTownGetsAsManyAsAreGoodForIt() {
        final Server server = new Server(helpers -> new double[]{8.9, 5.8, 0.0, 4.1, 0.0, 4.6}[helpers]).run(20_000);
        assertEquals(3, server.choice.chosen());
        assertEquals(8.9 / 4.1, server.choice.gain(), 0.01);
    }

    @Test
    void aFightWithPluginsGetsNone() {
        final Server server = new Server(helpers -> new double[]{12.0, 11.4, 0.0, 11.2, 0.0, 13.0}[helpers]).run(20_000);
        assertEquals(0, server.choice.helpers());
        assertFalse(server.choice.rests());
    }

    @Test
    void anEmptyServerLetsThemSleepAndTriesNothing() {
        final Server server = new Server(helpers -> 1.0).run(20_000);
        assertEquals(0, server.choice.helpers());
        assertEquals(0, server.trials);
        server.tick = helpers -> 60.0 / (1.0 + 0.75 * helpers);
        server.run(40);
        assertEquals(3, server.choice.helpers(), "they help as soon as there is much to do");
        server.run(20_000);
        server.tick = helpers -> 1.0 / (1.0 + 0.75 * helpers);
        server.run(60);
        assertEquals(0, server.choice.helpers());
    }

    @Test
    void theLimitsOfRestDoNotFlap() {
        final Server server = new Server(helpers -> helpers == 0 ? 5.9 : 3.0);
        assertEquals(0, server.run(10_000).choice.helpers());
        server.tick = helpers -> helpers == 0 ? 6.1 : helpers == 1 ? 4.5 : 3.0;
        server.run(20_000);
        assertEquals(3, server.choice.helpers());
        final int trials = server.trials;
        server.run(2_000);
        assertEquals(3, server.choice.helpers());
        assertTrue(server.trials - trials <= 2);
    }

    @Test
    void moreThreadsHaveToEarnWhatTheyCost() {
        final Cost alone = new Cost(12.0 * MS, 30.0 * MS, 20_000.0, 0.0);
        assertTrue(HelperChoice.isWorthIt(1.1, 1.5, alone, new Cost(8.0 * MS, 40.0 * MS, 30_000.0, 0.0)));
        assertFalse(HelperChoice.isWorthIt(1.1, 1.05, alone, new Cost(11.4 * MS, 31.0 * MS, 20_000.0, 0.0)), "too little");
        assertFalse(HelperChoice.isWorthIt(1.1, 1.5, alone, new Cost(8.0 * MS, 40.0 * MS, 700_000.0, 0.0)), "the network threads wait for a processor, so answers come later");
        assertFalse(HelperChoice.isWorthIt(1.1, 1.5, alone, new Cost(8.0 * MS, 70.0 * MS, 30_000.0, 0.0)), "too dear");
        assertFalse(HelperChoice.isWorthIt(1.1, 1.5, alone, new Cost(8.0 * MS, 40.0 * MS, 30_000.0, 4.0 * MS)), "the server is stopped for using too much");
    }

    @Test
    void whatWasClearIsNotAskedAgainSoon() {
        final HelperChoice choice = new HelperChoice(NUMBERS, 3, 150, 19_200, false);
        choice.cycle(20.0 * MS, true, true, false);
        int next = -1;
        while (next != 3) {
            next = choice.next(20.0 * MS, true, true);
        }
        choice.answer(3, 2.0, 20, new Cost(40.0 * MS, 0.0, 0.0, 0.0), new Cost(20.0 * MS, 0.0, 0.0, 0.0), true);
        while (next != 1) {
            next = choice.next(20.0 * MS, true, true);
            if (next > 1) {
                choice.answer(next, 1.0, 10, new Cost(20.0 * MS, 0.0, 0.0, 0.0), new Cost(20.0 * MS, 0.0, 0.0, 0.0), true);
            }
        }
        choice.lost(1, true);
        for (int i = 0; i < 590; ++i) {
            next = choice.next(20.0 * MS, true, true);
            assertTrue(next == -1 || next == 5);
            if (next == 5) {
                choice.answer(5, 1.0, 10, new Cost(20.0 * MS, 0.0, 0.0, 0.0), new Cost(20.0 * MS, 0.0, 0.0, 0.0), true);
            }
        }
        choice.otherLoad(false);
        for (int i = 0; i < 151 && next != 1; ++i) {
            next = choice.next(20.0 * MS, true, true);
        }
        assertEquals(1, next);
    }

    @Test
    void whoIsAlwaysAskedLaterIsAskedInTheEnd() {
        final HelperChoice choice = new HelperChoice(NUMBERS, 3, 150, 19_200, false);
        choice.cycle(20.0 * MS, true, true, false);
        int ticks = 0;
        while (choice.next(20.0 * MS, false, true) < 0) {
            ++ticks;
        }
        assertTrue(ticks >= 290 && ticks < 310, ticks + " ticks");
    }

    @Test
    void whenThereIsMoreToDoMoreThreadsAreTriedAtOnce() {
        final Server server = new Server(helpers -> new double[]{8.0, 7.9, 0.0, 7.8, 0.0, 7.7}[helpers]).run(20_000);
        assertEquals(0, server.choice.chosen());
        server.tick = helpers -> 60.0 / (1.0 + 0.75 * helpers);
        server.choice.otherLoad(true);
        server.run(200);
        assertTrue(server.choice.chosen() >= 3);
    }

    @Test
    void whileManyJoinNothingIsTakenAway() {
        final Server server = new Server(helpers -> new double[]{8.9, 5.8, 0.0, 4.1, 0.0, 4.6}[helpers]).run(20_000);
        server.tick = helpers -> 15.0; // what they do takes the server thread
        server.calm = false;
        server.choice.otherLoad(false);
        server.run(1_000);
        assertEquals(3, server.choice.chosen());
        server.run(5_000);
        assertEquals(0, server.choice.chosen(), "but not for ever");
    }

    @Test
    void veryLongTicksAreAReasonForATrialAtOnce() {
        final Server server = new Server(helpers -> 15.0).run(20_000);
        assertEquals(0, server.choice.chosen());
        server.tick = helpers -> 90.0 / (1.0 + 0.75 * helpers);
        server.run(20);
        assertEquals(3, server.choice.chosen());
    }

    @Test
    void whereTheyAreNoGoodThatHappensSeldom() {
        final Server server = new Server(helpers -> 60.0 + 3.0 * helpers);
        int with = 0;
        for (int i = 0; i < 72_000; ++i) {
            server.run(1);
            if (i % 20 == 0) {
                server.choice.cycle(60.0 * MS, true, true, false);
            }
            with += server.choice.helpers() == 0 ? 0 : 1;
        }
        assertTrue(with < 3_600, with + " of 72,000 ticks");
    }

    @Test
    void afterAClearLossLongTicksBringNobodyBack() {
        final Server server = new Server(helpers -> 14.0 + 3.0 * helpers).run(1_000);
        assertEquals(0, server.choice.chosen());
        server.tick = helpers -> 60.0 + 9.0 * helpers; // many join the fight
        for (int i = 0; i < 100; ++i) {
            server.choice.cycle(60.0 * MS, true, true, false);
        }
        assertEquals(0, server.choice.chosen());
    }

    @Test
    void itBeginsWithoutThemAndFindsOutSoon() {
        final HelperChoice choice = new HelperChoice(new int[]{0, 1, 2}, 2, 150, 19_200, false);
        choice.cycle(9.0 * MS, true, true, false);
        assertFalse(choice.rests());
        assertEquals(0, choice.helpers());
        int ticks = 0;
        while (choice.chosen() != 2) {
            final int next = choice.next(9.0 * MS, true, true);
            if (next >= 0) {
                final double usual = 9.0 / (1.0 + 0.3 * choice.chosen());
                final double other = 9.0 / (1.0 + 0.3 * next);
                choice.answer(next, usual / other, next > choice.chosen() ? 20 : 0, new Cost(usual * MS, 0.0, 0.0, 0.0), new Cost(other * MS, 0.0, 0.0, 0.0), true);
            }
            assertTrue(++ticks < 200, "the usual number is the first one that is tried");
        }
    }

    @Test
    void withFewProcessorsNobodyIsWokenBeforeTicksAreLong() {
        final HelperChoice choice = new HelperChoice(new int[]{0, 1, 2}, 2, 150, 19_200, true);
        for (int i = 0; i < 1_000; ++i) {
            choice.cycle((i % 5 == 0 ? 60.0 : 25.0) * MS, true, true, false);
            assertTrue(choice.rests());
            assertEquals(-1, choice.next(25.0 * MS, true, true));
        }
        for (int i = 0; i < 100; ++i) {
            choice.cycle(80.0 * MS, true, false, false);
            assertTrue(choice.rests(), "not while many join");
        }
        for (int i = 0; i < 15; ++i) {
            choice.cycle(80.0 * MS, true, true, false);
        }
        for (int i = 0; i < 400; ++i) {
            assertEquals(-1, choice.next(80.0 * MS, true, false), "not while many join");
        }
        assertEquals(2, choice.next(80.0 * MS, true, true));
        choice.answer(2, 1.5, 19, new Cost(80.0 * MS, 0.0, 0.0, 0.0), new Cost(53.0 * MS, 0.0, 0.0, 0.0), true);
        assertEquals(2, choice.helpers());
        for (int i = 0; i < 3; ++i) {
            choice.cycle(10.0 * MS, true, true, false);
        }
        assertEquals(0, choice.helpers());
    }

    @Test
    void withFewProcessorsAndPlayersFarApartNobodyWaits() {
        final HelperChoice choice = new HelperChoice(new int[]{0, 1, 2}, 2, 150, 19_200, true);
        for (int i = 0; i < 100; ++i) {
            choice.cycle(25.0 * MS, true, false, true);
            assertTrue(choice.rests(), "ticks are short");
        }
        choice.cycle(35.0 * MS, true, false, true);
        assertTrue(choice.rests(), "one long cycle is nothing");
        choice.cycle(35.0 * MS, true, false, true);
        assertFalse(choice.rests());
        assertEquals(2, choice.next(35.0 * MS, true, false), "at once, although many join");
        choice.answer(2, 2.0, 20, new Cost(35.0 * MS, 0.0, 0.0, 0.0), new Cost(17.0 * MS, 0.0, 0.0, 0.0), false);
        assertEquals(2, choice.helpers());
        for (int i = 0; i < 1_000; ++i) {
            assertEquals(-1, choice.next(30.0 * MS, true, false), "while many join nothing is taken away");
        }
    }

    @Test
    void withFewProcessorsWhatHasLostIsNotTriedAtEachWaking() {
        final HelperChoice choice = new HelperChoice(new int[]{0, 1, 2}, 2, 150, 19_200, true);
        int trials = 0;
        for (int i = 0; i < 72_000; ++i) { // an hour in which it wakes and rests all the time, and more threads bring nothing
            final double tick = (i / 200 % 2 == 0 ? 40.0 : 10.0) * MS;
            if (i % 20 == 0) {
                choice.cycle(tick, true, false, true);
            }
            if (choice.next(tick, true, false) >= 0) {
                ++trials;
                choice.answer(2, 0.95, 5, new Cost(tick, 0.0, 0.0, 0.0), new Cost(tick / 0.95, 0.0, 0.0, 0.0), false);
            }
        }
        assertEquals(0, choice.chosen());
        assertTrue(trials <= 12, trials + " trials in an hour");
    }

    @Test
    void whenPlayersComeTogetherItIsCarefulAgain() {
        final HelperChoice choice = new HelperChoice(new int[]{0, 1, 2}, 2, 150, 19_200, true);
        choice.cycle(60.0 * MS, true, true, false);
        for (int i = 0; i < 13; ++i) {
            choice.cycle(60.0 * MS, true, true, false);
            assertTrue(choice.rests());
        }
        choice.cycle(60.0 * MS, true, true, false);
        assertFalse(choice.rests());
        for (int i = 0; i < 400; ++i) {
            assertEquals(-1, choice.next(60.0 * MS, true, false), "not while many join");
        }
    }

    private static HelperChoice chosenFarApart() {
        final HelperChoice choice = new HelperChoice(new int[]{0, 1, 2}, 2, 150, 19_200, true);
        choice.cycle(35.0 * MS, true, false, true);
        choice.cycle(35.0 * MS, true, false, true);
        assertEquals(2, choice.next(35.0 * MS, true, false));
        choice.answer(2, 2.0, 20, new Cost(35.0 * MS, 0.0, 0.0, 0.0), new Cost(17.0 * MS, 0.0, 0.0, 0.0), false);
        assertEquals(2, choice.helpers());
        return choice;
    }

    @Test
    void whoCameBecausePlayersWereFarApartGoesWhenTheyJoinOnePlace() {
        final HelperChoice choice = chosenFarApart();
        for (int i = 0; i < 200; ++i) {
            choice.cycle(25.0 * MS, true, false, i % 3 == 0); // now and then more than half are in one place
            assertEquals(2, choice.helpers());
        }
        for (int i = 0; i < 3; ++i) {
            choice.cycle(45.0 * MS, true, false, false);
        }
        assertEquals(0, choice.helpers());
        for (int i = 0; i < 200; ++i) {
            choice.cycle(60.0 * MS, true, false, false);
            assertTrue(choice.rests(), "not while many join one place");
            assertEquals(-1, choice.next(60.0 * MS, true, false));
        }
    }

    @Test
    void whoWasComparedInOnePlaceStays() {
        final HelperChoice choice = chosenFarApart();
        int next = -1;
        for (int i = 0; i < 1_000 && next < 0; ++i) {
            if (i % 20 == 0) {
                choice.cycle(25.0 * MS, true, true, false);
            }
            next = choice.next(25.0 * MS, true, true);
        }
        assertTrue(next == 0 || next == 1);
        choice.answer(next, 0.7, 20, new Cost(25.0 * MS, 0.0, 0.0, 0.0), new Cost(35.0 * MS, 0.0, 0.0, 0.0), true);
        for (int i = 0; i < 50; ++i) {
            choice.cycle(25.0 * MS, true, false, false);
            assertEquals(2, choice.helpers(), "it is good in this place too");
        }
    }

    @Test
    void whatIsLostWhileManyJoinIsAskedAgainSoon() {
        final HelperChoice choice = new HelperChoice(new int[]{0, 1, 2}, 2, 150, 19_200, true);
        choice.cycle(35.0 * MS, true, false, true);
        choice.cycle(35.0 * MS, true, false, true);
        assertEquals(2, choice.next(35.0 * MS, true, false));
        int last = 0;
        int trials = 0;
        for (int i = 0; i < 72_000; ++i) {
            if (i == 0 || choice.next(35.0 * MS, true, false) >= 0) {
                assertTrue(trials > 3 || i - last <= 300, i - last + " ticks before trial " + trials);
                last = i;
                ++trials;
                choice.answer(2, 0.9, 4, new Cost(35.0 * MS, 0.0, 0.0, 0.0), new Cost(39.0 * MS, 0.0, 0.0, 0.0), false);
            }
        }
        assertTrue(trials > 4 && trials <= 14, trials + " trials in an hour");
    }

    @Test
    void whoHasLostTwiceIsNotAskedAgainForEveryChange() {
        final Server server = new Server(helpers -> 14.0 + helpers);
        int trials = 0;
        for (int i = 0; i < 24; ++i) { // a fight in which every 10 seconds more or less is to do
            server.run(200);
            server.choice.otherLoad(i % 2 == 0);
            trials = i == 7 ? server.trials : trials;
        }
        assertEquals(0, server.choice.chosen());
        assertTrue(server.trials - trials <= 6, server.trials - trials + " trials in 160 seconds");
    }

    @Test
    void whatOnlyHalfOfTheComparisonsSayIsNoAnswer() {
        final HelperChoice choice = new HelperChoice(NUMBERS, 3, 150, 19_200, false);
        final Cost slow = new Cost(20.0 * MS, 0.0, 0.0, 0.0);
        final Cost fast = new Cost(15.0 * MS, 0.0, 0.0, 0.0);
        choice.answer(3, 1.33, 12, slow, fast, true);
        assertEquals(0, choice.chosen());
        choice.answer(3, 1.33, 18, slow, fast, true);
        assertEquals(3, choice.chosen());
        choice.answer(1, 0.75, 12, fast, slow, true);
        assertEquals(1, choice.chosen(), "more threads have to prove it again and again");
    }

    @Test
    void trialsCostOnePercent() {
        final java.util.Random random = new java.util.Random(7L);
        final HelperChoice choice = new HelperChoice(NUMBERS, 3, 150, 19_200, false);
        double usual = 0.0;
        double lost = 0.0;
        for (int i = 0; i < 24_000; ++i) { // a fight of 20 minutes: more threads are a quarter slower, but each trial says something else
            final double tick = 14.0 + (choice.chosen() == 0 ? 0.0 : 3.5);
            usual += 14.0;
            lost += tick - 14.0;
            if (i % 20 == 0) {
                choice.cycle(tick * MS, true, true, false);
            }
            if (i % 300 == 0) {
                choice.otherLoad(i % 600 == 0);
            }
            final int next = choice.next(tick * MS, true, true);
            if (next >= 0) {
                final double other = 14.0 + (next == 0 ? 0.0 : 3.5);
                final double faster = tick / other * Math.exp(0.15 * random.nextGaussian());
                final int agree = Math.max(0, Math.min(20, 10 + (int)Math.round((next > choice.chosen() ? 1 : -1) * 25.0 * Math.log(faster) + 2.0 * random.nextGaussian())));
                lost += Math.max(0.0, other - tick) * 44;
                choice.paid((other - tick) * MS * 44);
                choice.answer(next, faster, agree, new Cost(tick * MS, 0.0, 0.0, 0.0), new Cost(other * MS, 0.0, 0.0, 0.0), true);
            }
        }
        assertTrue(lost < 0.02 * usual, 100.0 * lost / usual + " %");
    }
}
