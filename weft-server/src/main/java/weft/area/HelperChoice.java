package weft.area;

import java.util.Arrays;

/**
 * How many threads should help the server thread, by what was measured. It tries the next smaller and larger ones, none at all, and from none the one that is good on most machines of this
 * size, one after the other: soon at first, then less and less often as long as the answer stays the same.
 *
 * <p>It begins with the usual number: whoever starts a server, or joins it, has all of them at once and waits for no trial. They go only where a trial has shown that fewer are better, and come back when that
 * is over, see {@link #first}.</p>
 *
 * <p>Otherwise fewer threads are right until the contrary is shown. More of them have to be faster in most of the comparisons and not only in the middle, because the ticks of a fight differ by more than what is asked
 * for. They have to earn what they cost, see {@link #isWorthIt}. And all trials together may cost one percent of the time that ticks take, see {@link #paid}. This class knows no server and no clock: {@link HelperGain} runs the trials.</p>
 */
final class HelperChoice {

    /**
     * What a tick costs in one of two ways that are compared, in nanoseconds.
     *
     * @param tick     on the clock, in the middle
     * @param used     processor time of the server thread and of those that help it, from one tick to the next
     * @param waited   how long a network thread waits for a processor when it has something to do
     * @param stopped  how long the system stops the whole server in it because it has used up its part of the machine
     */
    record Cost(double tick, double used, double waited, double stopped) {
    }

    /** More threads have to make a tick faster by so much to be woken, and by so much to stay awake. */
    private static final double TO_BEGIN = 1.10;
    private static final double TO_STAY = 1.05;
    /** The same against none at all: then nobody has to be asked or waited for. */
    private static final double TO_STAY_AWAKE = 1.08;
    /** Of 20 comparisons so many have to say that more threads are faster. By chance 15 of 20 do so in 2 of 100 trials, and 14 in 6. */
    private static final int VOTES_TO_BEGIN = 15;
    private static final int VOTES_TO_STAY = 14;
    /** Trials may cost that part of the time that ticks take, and more where they are long: there an answer is worth more. Nanoseconds that they may take in advance. */
    private static final double SHARE = 0.01;
    private static final double SHARE_OF_LONG = 0.03;
    private static final double CREDIT = 100.0E6;
    /** Milliseconds of processor time that a millisecond of a tick is worth. */
    private static final double MOST_PRICE = Double.parseDouble(System.getProperty("weft.areas.gain.price", "6"));
    /** From one tick to the next. */
    private static final double TICK = 50.0E6;
    /** So much slower or faster is no accident. */
    static final double CLEAR = 1.33;
    /** A tick that could take longer is not tried if there is something nearer to try. */
    private static final double LONG = 40.0E6;

    /**
     * Nanoseconds that a tick would take the server thread alone. Below the first one nobody helps, above the second one they may. No player notices whether a tick takes 5 or 3 ms, but on a machine with many
     * small servers the processor time counts: five players far apart take 5 ms on an EPYC.
     */
    private static final double IDLE = 4.5E6;
    private static final double BUSY = 6.0E6;
    private static final int CYCLES_TO_REST = 3;
    /** While ticks are shorter nobody asks whether fewer threads would do: helpers are there from the start on, and what they cost then nobody notices. */
    private static final double MATTERS = BUSY;
    /**
     * The same where there are few processors. A helper takes one there that network threads and the garbage collector use, and the trials alone made a fight with many plugins 6 to 25 % slower on 4 virtual
     * processors. So nobody is woken before the ticks are so long, for some time after the last ones have joined, that players are about to notice it. If the players are far apart nothing of that is so: then
     * they are woken, and tried, as soon as ticks are that long, also while more join. See {@link Spread}.
     */
    private static final double FEW_IDLE = 20.0E6;
    private static final double FEW_BUSY = 30.0E6;
    private static final int FEW_CYCLES_TO_WAKE = 15;
    /** So many times in a row the players have to be far apart, and ticks as long. */
    private static final int WIDE_CYCLES_TO_WAKE = 2;
    /** So many times in a row they are in one place while more join: then those have to go who came because the players were far apart. */
    private static final int CYCLES_TO_LEAVE = 3;
    /** So many trials that are lost while many join say nothing about later: chunks are made then, and the code is new. */
    private static final int LOSSES_WHILE_MOVING = 3;
    /** As long as nobody has measured it: how much faster one more thread makes a tick. */
    private static final double GUESS = 0.25;

    /**
     * Nanoseconds. A server whose ticks are so long tries the usual number of threads at once if it has fewer, whatever trials have cost before. It does not get them without a trial: while 100 fighters joined at
     * the same time three helpers made it half as slow again for 20 seconds. That happens less and less often, and not for some time after a trial in which more threads were clearly slower.
     */
    private static final double TOO_LONG = 40.0E6;

    /** More threads that are only so many times as fast have clearly lost: what they do hinders the server thread. */
    private static final double HINDERS = 0.9;

    private static final int CYCLE = BlockTrial.CYCLE;
    /**
     * One comparison is wrong by so much, as the logarithm of how many times as fast a tick is. Measured with the ticks of servers on which nothing changed: 0.09 to 0.10 in a fight of 100 players and in a
     * town, in the fine way of {@link BlockTrial}. So one alone does not always see a loss of 10 percent. That is why several are taken together, see {@link #against}: n of them are wrong by this divided by the root of n.
     */
    private static final double WRONG_BY = 0.10;
    /** What is known from before loses so much with every comparison: in the long run it is as if there were six of them. */
    private static final double REMEMBERS = 0.85;
    /** As long as it can not be said whether helpers hinder they are compared again soon, so many times in a row at most. */
    private static final int ASKS_AGAIN = 6;
    /** So many times as long as ever when they were asked, or as short, ticks have to be, for so many cycles, to ask again. */
    private static final double GROWS = 1.6;
    private static final int CYCLES_TO_GROW = 2;
    /** Helpers with which ticks are only so many times as fast have to go. */
    private static final double STANDS = 0.97;
    /** Ticks that were less than so many times as long with them were hardly longer. */
    private static final double HARDLY = 1.10;
    private static final int BACK = 8;
    /** Nanoseconds. So much longer network threads may wait for a processor because of helpers that are there from the start on. */
    private static final double NOTICES = 250_000.0;

    /** Ticks between two trials at least, so that what one has changed is over. */
    private static final int GAP = 60;

    private final int[] numbers;
    /** Index of the number that is good on most machines of this size. */
    private final int normal;
    private final int soon;
    private final int seldom;
    /** For each of the numbers: ticks until it is tried again, and how many they were the last time. */
    private final int[] left;
    private final int[] pauses;
    /** So many trials it has lost one after the other. */
    private final int[] losses;
    private final boolean few;
    /** The usual number helps from the start on. Off: nobody does before a trial. */
    private final boolean eager;
    /** The usual number helps although nobody has measured it here: only fewer are tried, and only while ticks are so long that it matters. */
    private boolean first;
    /** Once more than a trial has shown that they are no good, it is over when ticks have been short for so many cycles. */
    private int idle;
    /** The players have been far apart since they were last asked in one place. */
    private boolean wasApart;
    /** Ticks for which players who go far apart do not bring the helpers back, and how many they were the last time: they have been there for that and lost. */
    private int apartLeft;
    private int apartPause;
    /** They have lost while the players were far apart, and those still are. */
    private boolean lostApart;
    /** They have come back because the players went far apart. */
    private boolean cameApart;
    /** Where they had to go ticks were so many times as long with them. */
    private double slower = 1.0;
    /** For each of the numbers below the one in use: what the comparisons said together, each the logarithm of how many times as fast ticks are with the one in use, and how many they were. */
    private final double[] said;
    private final double[] weight;
    /** So many times in a row it was asked again soon, and ticks until that. */
    private int asks;
    private int askAgain;
    /** Ticks since they had to go, and after how many they come back if ticks were hardly longer with them: that can have been an accident. */
    private int away;
    private int backPause;
    /**
     * Nanoseconds that the longest and the shortest tick took when they were compared with none in one place and stayed, 0 if never. What holds for ten players need not hold for a hundred. Between the two nobody
     * asks again: there are servers that change to and fro every few seconds, and those would be asked for ever.
     */
    private double asked;
    private double low;
    /** For so many cycles ticks have been much longer than that, or much shorter. */
    private int grown;
    /** What a tick takes now. */
    private double tick;
    /** The same for players who come together: they have been compared in one place and were good for it. */
    private int placeLeft;
    private int placePause;
    /** There are few processors, and most players are in one place. */
    private boolean careful;
    /** For so many cycles the players have been far apart. */
    private int apart;
    /** Those that help were chosen because of that, and nobody has compared them since the players are in one place. */
    private boolean early;
    private int together;
    private int gap;
    private int blocked;
    /** Nanoseconds that trials have cost and that are not earned yet. */
    private double debt;
    /** For so many ticks players have been coming or going. */
    private int moving;
    /** Index of the number that is used. */
    private int now;
    /** How many times as fast as alone a tick is with it. 0: not measured. */
    private double gain;
    /** Ticks until long ticks are a reason for a trial again, and how many they were the last time. */
    private int again;
    private int againPause;
    private boolean rests = true; // nobody is there yet
    private int quiet;
    private int loud;

    /**
     * @param numbers of threads that can be chosen, the smallest first, which is 0
     * @param normal  the one that is good on most machines of this size
     * @param soon    ticks until the first trials
     * @param seldom  ticks between two trials at most
     * @param few     there are few processors
     * @param eager   the usual number helps from the start on
     */
    HelperChoice(final int[] numbers, final int normal, final int soon, final int seldom, final boolean few, final boolean eager) {
        this.numbers = numbers;
        this.normal = Math.max(0, Arrays.binarySearch(numbers, normal));
        this.soon = soon;
        this.seldom = seldom;
        this.left = new int[numbers.length];
        this.pauses = new int[numbers.length];
        this.losses = new int[numbers.length];
        this.said = new double[numbers.length];
        this.weight = new double[numbers.length];
        this.few = this.careful = few;
        this.againPause = soon;
        Arrays.fill(this.left, soon);
        Arrays.fill(this.pauses, soon);
        this.eager = eager;
        this.apartPause = this.placePause = soon;
        this.backPause = BACK * soon;
        if (eager) {
            this.begin();
        }
    }

    /** So many are to help in the next tick. */
    int helpers() {
        return this.rests ? 0 : this.numbers[this.now];
    }

    /** The same if there was enough to do. */
    int chosen() {
        return this.numbers[this.now];
    }

    boolean rests() {
        return this.rests;
    }

    double gain() {
        return this.gain;
    }

    /** Another 20 ticks are over, and this was the one in the middle. While nothing is tried. {@code calm} as in {@link #next}, {@code wide} as in {@link Spread#isWide}. */
    void cycle(final double tick, final boolean mayRest, final boolean calm, final boolean wide) {
        this.apart = wide ? this.apart + 1 : 0;
        this.careful = this.few && this.apart < WIDE_CYCLES_TO_WAKE;
        if (this.eager && this.helps(tick, wide)) {
            return;
        }
        if (!this.eager) {
            this.together = this.early && !wide && !calm ? this.together + 1 : 0;
            if (this.together >= CYCLES_TO_LEAVE) {
                this.leave();
            }
        }
        final double alone = tick * (this.rests || this.numbers[this.now] == 0 ? 1.0 : this.gain != 0.0 ? this.gain : 1.0 + GUESS * this.numbers[this.now]);
        if (this.rests) {
            this.loud = alone < (this.few ? FEW_BUSY : BUSY) ? 0 : this.few && !wide && !calm ? this.loud : this.loud + 1;
            this.rests = mayRest && this.loud < (this.careful ? FEW_CYCLES_TO_WAKE : this.few ? WIDE_CYCLES_TO_WAKE : 1);
            this.quiet = 0;
            if (!this.rests && !this.careful && this.few && this.losses[this.normal] == 0) {
                this.left[this.normal] = 0; // it has never lost, and the ticks are long already
            }
        } else {
            this.quiet = mayRest && alone < (this.few ? FEW_IDLE : IDLE) ? this.quiet + 1 : 0;
            this.rests = this.quiet >= CYCLES_TO_REST;
            this.loud = 0;
            this.askIfTooLong(tick);
        }
    }

    private void askIfTooLong(final double tick) {
        if (tick > TOO_LONG && this.now < this.normal && this.again <= 0) {
            this.left[this.normal] = 0;
            this.gap = 0;
            this.debt = Math.min(this.debt, CREDIT);
            this.again = this.againPause;
            this.againPause = Math.min(this.seldom, 2 * this.againPause);
        }
    }

    /** As at the start: the usual number helps, and whatever was measured is forgotten. Only if they help from the start on. */
    void begin() {
        this.first = true;
        this.now = this.normal;
        this.gain = 0.0;
        this.rests = false;
        this.quiet = this.loud = this.idle = this.together = 0;
        this.early = this.cameApart = false;
        this.asked = this.low = 0.0;
        this.gap = 0;
        this.forget();
        Arrays.fill(this.left, this.soon);
        Arrays.fill(this.pauses, this.soon);
        Arrays.fill(this.losses, 0);
    }

    /**
     * Helpers are there from the start on, see {@link #first}. Where a trial has sent them away they come back when there is little to do, because that place is not what it was, and when the players go far apart.
     *
     * @return whether somebody helps. If not it goes on as if nobody had from the start on
     */
    private boolean helps(final double tick, final boolean wide) {
        this.apartLeft -= CYCLE;
        this.placeLeft -= CYCLE;
        if (this.now == 0) {
            this.idle = tick * this.slower < IDLE ? this.idle + 1 : 0;
            this.together = wide ? 0 : this.together + 1;
            this.lostApart &= this.together < CYCLES_TO_LEAVE;
            this.away += CYCLE;
            final boolean back = this.slower < HARDLY && this.away >= this.backPause;
            if (!back && this.idle < CYCLES_TO_REST && (this.apart < WIDE_CYCLES_TO_WAKE || this.apartLeft > 0 || this.lostApart)) {
                return false;
            }
            final boolean apart = !back && this.idle < CYCLES_TO_REST;
            this.backPause = back ? Math.min(this.seldom, 2 * this.backPause) : this.backPause;
            this.begin();
            this.cameApart = apart;
        }
        this.together = wide ? 0 : this.together + 1;
        if (this.apart >= WIDE_CYCLES_TO_WAKE) {
            this.wasApart = true;
        } else if (this.wasApart && this.together >= CYCLES_TO_LEAVE && this.placeLeft <= 0) { // what was measured was another server
            this.wasApart = false;
            this.first = true;
            this.forget();
        }
        this.grown = this.asked != 0.0 && !wide && (tick > GROWS * this.asked || tick >= MATTERS && tick * GROWS < this.low) ? this.grown + 1 : 0;
        if (this.grown >= CYCLES_TO_GROW) {
            this.grown = 0;
            this.first = true;
            this.forget();
        }
        this.rests = false;
        this.quiet = this.loud = 0;
        this.askIfTooLong(tick);
        return true;
    }

    /** Nobody has measured it in this one place, where helpers can hinder more than they help. Not while there are more than usual: those have won a trial, and are asked whether they are worth it. */
    private boolean asksAtOnce() {
        return this.first && this.askAgain <= 0 && this.now != 0 && this.now <= this.normal && this.apart == 0;
    }

    /** There was a trial while ticks took that long. */
    private void wasAsked() {
        if (this.apart == 0) {
            this.asked = Math.max(this.asked, this.tick);
            this.low = this.low == 0.0 ? this.tick : Math.min(this.low, this.tick);
        }
    }

    /** What was compared until now was another server. */
    private void forget() {
        Arrays.fill(this.said, 0.0);
        Arrays.fill(this.weight, 0.0);
        this.asks = this.askAgain = 0;
    }

    /**
     * Another comparison with fewer threads, and what all of them say together.
     *
     * @param faster so many times as fast a tick is with those that help
     * @param weight 1 for a whole trial, less for one that has ended early
     * @return whether those that help hinder. Not already if they bring nothing: they are there in case something happens, and whoever has started the server wants them
     */
    private boolean against(final int index, final double faster, final double weight) {
        this.said[index] = REMEMBERS * this.said[index] + weight * Math.log(faster);
        this.weight[index] = REMEMBERS * this.weight[index] + weight;
        return this.said[index] / this.weight[index] < Math.min(Math.log(STANDS), -this.unsure(index));
    }

    private double unsure(final int index) {
        return WRONG_BY / Math.sqrt(this.weight[index]);
    }

    /** Whether they could hinder all the same. */
    private boolean isOpen(final int index) {
        return this.said[index] / this.weight[index] < Math.log(STANDS) + this.unsure(index);
    }

    /**
     * Once per tick while nothing is tried.
     *
     * @param tick what a tick takes now
     * @param free nothing else is tried in the areas. If something always is, that is no reason to wait for ever
     * @param calm so many players are there as some seconds ago. While many join, nobody can say what fewer threads would be like: then nothing is taken away for a while.
     *             With few processors nothing at all is tried then, they are all at work, unless the players are far apart
     * @return the number to compare with, or -1
     */
    int next(final double tick, final boolean free, final boolean calm) {
        this.tick = tick;
        if (this.rests) {
            return -1;
        }
        for (int i = 0; i < this.left.length; ++i) {
            --this.left[i];
        }
        --this.again;
        --this.askAgain;
        this.debt = Math.max(0.0, this.debt - tick * (tick > LONG / 2.0 ? SHARE_OF_LONG : SHARE));
        this.moving = calm ? 0 : this.moving + 1;
        final boolean atOnce = tick >= MATTERS && this.asksAtOnce();
        if (--this.gap > 0 || this.debt > CREDIT && !atOnce) {
            return -1;
        }
        int best = -1;
        if (atOnce) { // also while many join: just then they can hinder most
            this.left[0] = 0;
            best = 0;
        }
        for (int i = atOnce ? this.numbers.length : 0; i < this.numbers.length; ++i) {
            if (this.eager && i < this.now && tick < MATTERS) {
                continue;
            }
            if (this.left[i] <= 0 && (i > this.now && !this.careful || this.moving == 0 || this.moving > 8 * this.soon) && this.mayTry(i, tick) && (best < 0 || this.left[i] < this.left[best] || this.now == 0 && i == this.normal && this.left[i] == this.left[best])) {
                best = i;
            }
        }
        if (best < 0 || !free && ++this.blocked < this.soon) {
            return -1;
        }
        this.blocked = 0;
        return this.numbers[best];
    }

    /** A trial has made the ticks in it so much longer, all together. */
    void paid(final double nanos) {
        this.debt += Math.max(0.0, nanos);
    }

    private boolean mayTry(final int index, final double tick) {
        if (index == this.now) {
            return false;
        } else if (index == this.now - 1 || index == this.now + 1) {
            return true;
        } else if (index == 0) { // at worst all threads have been at work all the time. Who has been compared before is known better
            return tick * (this.weight[0] == 0.0 ? this.numbers[this.now] + 1 : CLEAR * Math.max(1.0, Math.exp(this.said[0] / this.weight[0]))) < LONG;
        }
        return this.now == 0 && index == this.normal;
    }

    /** Whether a trial with that number is only about that. Its answer counts together with the ones before. */
    boolean asksWhetherTheyHinder(final int number) {
        return this.eager && number < this.numbers[this.now] && this.now <= this.normal;
    }

    /**
     * The other number was compared with the one in use.
     *
     * @param votes   of 20 comparisons so many say that the way with more threads is faster
     * @param clearly whether the server was calm meanwhile, so that a large difference means something
     * @param whole   whether the trial has gone on to its end
     */
    void answer(final int number, final double faster, final int votes, final Cost usual, final Cost other, final boolean clearly, final boolean whole) {
        final int index = Arrays.binarySearch(this.numbers, number);
        final boolean together = this.asksWhetherTheyHinder(number);
        final boolean wins = index > this.now ? votes >= VOTES_TO_BEGIN && isWorthIt(TO_BEGIN, faster, usual, other)
            : together ? this.hinders(index, 1.0 / faster, other, usual, clearly, whole ? 1.0 : 0.5) : votes < VOTES_TO_STAY || !isWorthIt(index == 0 ? TO_STAY_AWAKE : TO_STAY, 1.0 / faster, other, usual);
        if (index == 0 || this.now == 0) {
            this.gain = (index == 0) == wins ? 0.0 : wins ? faster : 1.0 / faster;
        } else if (wins && this.gain != 0.0) {
            this.gain *= faster;
        }
        final boolean again = !wins && together && index == 0 && this.isOpen(index) && this.asks < ASKS_AGAIN;
        this.settle(index, wins, again);
        if (index == 0) {
            this.slower = Math.max(1.0, together ? Math.exp(-this.said[index] / this.weight[index]) : faster);
            this.away = 0;
            this.backPause = wins || again ? this.backPause : BACK * this.soon;
        }
        if (wins) {
            this.become(index);
        }
        this.early = !this.eager && this.few && !this.careful && this.now != 0;
        if (again) {
            this.left[index] = this.pauses[index] = this.soon;
            this.gap = GAP;
        } else if (!wins) {
            this.lose(index, clearly && faster * CLEAR < 1.0);
            if (index > this.now && faster < HINDERS) {
                this.again = Math.max(this.again, 16 * this.soon);
            }
        }
    }

    /** The players have come together in one place, and more join them: what was measured was another server. As at the beginning. */
    private void leave() {
        this.now = 0;
        this.gain = 0.0;
        this.rests = true;
        this.loud = 0;
        this.early = false;
        this.together = 0;
        this.gap = GAP;
        Arrays.fill(this.left, this.soon);
        Arrays.fill(this.pauses, this.soon);
        Arrays.fill(this.losses, 0);
    }

    private void become(final int index) {
        final int before = this.now;
        this.now = index;
        if (index > before) {
            this.againPause = this.soon;
        }
        for (int i = 0; i < this.numbers.length; ++i) {
            if (index < before ? i < before : i > before) { // those on the other side have lost against the one before, or would: under another load
                this.left[i] = this.pauses[i] = this.soon;
                this.losses[i] = 0;
            }
        }
        this.left[before] = this.pauses[before] = Math.min(this.seldom, 2 * this.pauses[before]); // longer each time, or the choice goes to and fro for ever
        this.losses[before] = 1;
        this.gap = GAP;
        this.forget();
    }

    /** There is an answer, and it has not changed anything yet. */
    private void settle(final int index, final boolean wins, final boolean again) {
        if (index > this.now) {
            return;
        }
        if (again) { // nobody can say yet
            this.first = true;
            this.askAgain = this.soon;
            ++this.asks;
            this.wasAsked();
            return;
        }
        this.first &= this.eager && index != 0; // whether one of them would do says nothing about none
        if (!wins && this.apart > 0) {
            this.apartPause = this.soon;
        }
        if (!this.eager || index != 0) {
            return;
        }
        if (wins) {
            this.rests = this.few; // from now on as without helpers from the start on: nobody tries it before ticks are long
            this.loud = this.idle = 0;
            this.lostApart = this.apart > 0;
            if (this.lostApart || this.cameApart) { // who loses in one place has not shown anything about the other
                this.apartLeft = this.apartPause;
                this.apartPause = Math.min(this.seldom, 2 * this.apartPause);
            }
            this.placePause = this.soon;
        } else if (this.apart == 0) {
            this.wasAsked();
            this.placeLeft = this.placePause;
            this.placePause = Math.min(this.seldom, 2 * this.placePause);
        }
    }

    /** The other number was so slow that the trial was given up. */
    void lost(final int number, final boolean clearly) {
        final int index = Arrays.binarySearch(this.numbers, number);
        final boolean again = !clearly && index == 0 && this.asksWhetherTheyHinder(number) && this.asks < ASKS_AGAIN;
        this.settle(index, false, again);
        if (again) { // some long ticks while many join: that says little, and nothing about later
            ++this.asks;
            this.askAgain = 2 * this.soon;
        }
        this.lose(index, clearly);
    }

    private void lose(final int index, final boolean clearly) {
        if (++this.losses[index] <= LOSSES_WHILE_MOVING && this.few && !this.careful && this.moving > 0 && index > this.now) {
            this.left[index] = Math.max(this.pauses[index], 2 * this.soon);
        } else {
            this.left[index] = this.pauses[index] = Math.min(this.seldom, this.pauses[index] * (clearly ? 4 : 2));
        }
        if (clearly) { // still fewer threads, or still more, would lose more
            for (int i = index < this.now ? 0 : index + 1; i < (index < this.now ? index : this.numbers.length); ++i) {
                this.left[i] = Math.max(this.left[i], this.left[index]);
            }
        }
        if (this.now == 0 && index == this.normal) { // fewer hardly ever win where this many have lost, and in a fight every trial is a loss
            for (int i = 1; i < index; ++i) {
                this.left[i] = Math.max(this.left[i], this.left[index]);
            }
        }
        this.gap = GAP;
    }

    /**
     * What was measured does not count any more.
     *
     * @param more there is more to do than before: more threads are tried at once
     */
    void otherLoad(final boolean more) {
        for (int i = 0; i < this.left.length; ++i) {
            if (i > this.now && Math.max(this.losses[i], this.now == 0 ? this.losses[this.normal] : 0) >= 2) { // the ticks of a fight differ by that much all the time
                this.left[i] = Math.min(this.left[i], this.pauses[i] / 2);
                continue;
            }
            this.left[i] = more && i > this.now ? 0 : Math.min(this.left[i], this.soon);
            this.pauses[i] = Math.max(this.soon, this.pauses[i] / 2);
        }
    }

    /**
     * Whether fewer are better than those that help, by what all comparisons say together.
     *
     * @param faster so many times as fast a tick is with more
     * @param calm   while many join network threads wait for other reasons too, then only ticks count
     */
    private boolean hinders(final int index, final double faster, final Cost none, final Cost some, final boolean calm, final double weight) {
        final double before = none.tick + none.stopped;
        final double after = none.tick / faster + some.stopped;
        return this.against(index, before / after, weight) || isCostly(faster, none, some, calm);
    }

    /** What is no accident although it was measured only once: the system stops the whole server for using too much, or network threads wait longer for a processor. */
    static boolean isCostly(final double faster, final Cost none, final Cost some, final boolean calm) {
        final double before = none.tick + none.stopped;
        final double after = none.tick / faster + some.stopped;
        if (before < after * STANDS && some.stopped - none.stopped > (1.0 - STANDS) * before) {
            return true;
        }
        return calm && some.waited - none.waited > Math.max(0.0, before * before - after * after) / (4.0 * TICK) + NOTICES;
    }

    /**
     * Whether the way with more threads is worth what it costs. The tick has to be shorter, also with the time in which the whole server was stopped for using too much. An answer to a player waits for
     * the tick, and it passes the network threads twice: what it gains in the one must not be lost in the other. And there has to be some use for the processor time: on a full machine it is taken from
     * somebody else.
     *
     * @param needed so many times as fast the tick has to be
     * @param faster so many times as fast it is
     */
    static boolean isWorthIt(final double needed, final double faster, final Cost fewer, final Cost more) {
        final double before = fewer.tick + fewer.stopped;
        final double after = fewer.tick / faster + more.stopped;
        if (before < after * needed) {
            return false;
        }
        final double sooner = (before * before - after * after) / (2.0 * TICK); // who comes at any time meets a tick that often and waits for half of it
        if (2.0 * (more.waited - fewer.waited) > sooner) {
            return false;
        }
        return more.used - fewer.used <= MOST_PRICE * (before - after);
    }
}
