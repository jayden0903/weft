package weft.team;

import java.util.concurrent.atomic.AtomicInteger;
import javax.annotation.Nullable;
import weft.area.Crew;

/**
 * The plan of the next pass, made by a thread that has nothing to do while the main thread tells the players what has moved. Nobody moves between that and the turns, so the plan is still right when
 * they begin, and all threads begin with turns.
 *
 * <p>If somebody has moved after all, the plan is made again: {@link Cards#version} says so. The thread reads cards, and a few entities whose card says that it has to. Whoever writes an entity
 * tells its card before, and that waits for the thread ({@link #beforeWrite}).</p>
 */
final class Ahead implements Runnable {

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final int NOTHING = 0;
    private static final int OFFERED = 1;
    private static final int TAKEN = 2;
    private static final int DONE = 3;
    private static final int FAILED = 4;

    private final CardPlan plan;
    private final Member member = new Member(0);
    private final AtomicInteger state = new AtomicInteger();
    /** Whose plan it is. */
    @Nullable private Cards cards;
    private int version;
    private int threads;
    private double part;
    private boolean isPrepared;
    /** How many were known when it was begun. */
    private int interests;

    /** The other thread also writes the cards of those that have changed since the last pass. */
    private static final weft.Switch CARDS = weft.Switch.of("team.aheadCards", true);

    /** New ones at the end of the list have their turns after the plan. Off: the plan is made again for them. */
    private static final weft.Switch LATE = weft.Switch.of("team.late", true);

    /** Other threads take pieces of the second step when they have nothing else to do: it is most of a plan, and the main thread can be at the turns before one thread is done with it. */
    private static final weft.Switch PIECES = weft.Switch.of("team.aheadPieces", true);

    private final weft.area.Split split = new weft.area.Split(this::use);

    // counted
    long used;
    long followed;
    long late;
    long withdrawn;
    long changed;
    /** By the set of reasons, see {@link Cards#reasons}. */
    private final int[] why = new int[32];
    private long changedCards;
    /** What the main thread needs for this, and the other one. */
    long nanos;
    long otherNanos;

    Ahead(final CardPlan plan) {
        this.plan = plan;
    }

    /** Main thread. */
    void begin(final Cards cards, final int threads, final double part) {
        final long start = System.nanoTime();
        this.drop();
        this.member.reset();
        this.cards = cards;
        this.threads = threads;
        this.part = part;
        if (CARDS.on()) {
            cards.beginAhead();
            Cards.unsettled = true;
            this.isPrepared = false;
        } else {
            cards.isAsBefore();
            this.prepare();
            this.isPrepared = true;
        }
        this.state.set(OFFERED);
        Crew.aside(this);
        this.nanos += System.nanoTime() - start;
    }

    private void prepare() {
        this.plan.prepare(this.cards, this.cards.size, this.threads, this.part);
        this.version = this.cards.version;
        java.util.Arrays.fill(this.cards.reasons, 0);
        this.interests = Interests.count();
    }

    @Override
    public void run() {
        if (!this.state.compareAndSet(OFFERED, TAKEN)) {
            return;
        }
        final long start = System.nanoTime();
        int end = FAILED;
        try {
            if (!this.isPrepared) {
                this.cards.finishAhead(); // of those that somebody has written since the last pass
                this.prepare();
                Cards.unsettled = false;
            }
            this.cards.sort();
            this.plan.enter(this.member);
            if (PIECES.on()) {
                this.split.run(this.plan.pieceCount);
            } else {
                for (int piece = 0; piece < this.plan.pieceCount; ++piece) {
                    this.plan.use(piece);
                }
            }
            this.plan.link(this.member, this.threads);
            end = this.interests == Interests.count() ? DONE : FAILED;
        } catch (final Throwable thrown) { // the pass plans again, and if that fails too it is thrown there
            if (this.interests == Interests.count()) { // else somebody has searched for something new meanwhile, and the plan has no room for it
                LOGGER.error("A plan could not be made ahead", thrown);
            }
        } finally {
            Cards.unsettled = false;
            this.otherNanos += System.nanoTime() - start;
            this.state.set(end);
        }
    }

    private void use(final int piece) {
        final long start = weft.Picture.start();
        this.plan.use(piece);
        weft.Picture.end(weft.Picture.Piece.USE, piece, start);
    }

    boolean isBusy() {
        return this.state.get() == TAKEN;
    }

    /** Before an entity of a list is written or leaves it, outside of a pass. */
    void beforeWrite() {
        if (this.state.get() != NOTHING && this.state.get() < DONE) {
            this.stop();
        }
    }

    /** Afterwards nobody makes a plan. */
    private void stop() {
        if (this.state.compareAndSet(OFFERED, NOTHING)) {
            Cards.unsettled = false;
            ++this.withdrawn;
            return;
        }
        while (this.state.get() == TAKEN) {
            Thread.onSpinWait();
        }
    }

    /** Main thread, at the start of a pass. Whether there is a plan for it. If not, the cards are up to date, but nobody has planned. */
    boolean take(final Cards cards, final int threads) {
        final int before = this.state.get();
        if (this.split.has()) {
            this.split.take();
        }
        this.stop();
        final int state = this.state.getAndSet(NOTHING);
        final boolean own = this.cards == cards;
        this.cards = null;
        if (state == FAILED) {
            this.plan.forget();
        }
        if (state != DONE || !own || threads != this.threads) {
            this.late += before == NOTHING ? 0 : 1;
            cards.update();
            return false;
        }
        if (!cards.isAsBefore() || cards.version != this.version) {
            if (LATE.on() && cards.version == this.version + 1 && cards.reasons[4] == 1 && cards.reasons[0] + cards.reasons[1] + cards.reasons[2] + cards.reasons[3] == 0 && this.plan.follow(cards.size, threads)) {
                ++this.followed;
                this.plan.renew();
                return true;
            }
            ++this.changed;
            int kinds = 0;
            for (int i = 0; i < cards.reasons.length; ++i) {
                kinds |= cards.reasons[i] > 0 ? 1 << i : 0;
            }
            ++this.why[kinds];
            this.changedCards += cards.reasons[0];
            cards.update();
            return false;
        }
        ++this.used;
        this.plan.renew();
        return true;
    }

    /** The pass does not come. Nobody may stay in memory for it. */
    void drop() {
        if (this.cards != null) {
            this.stop();
            if (this.state.getAndSet(NOTHING) == FAILED) {
                this.plan.forget();
            }
            this.cards = null;
            this.plan.release();
        }
    }

    String describe() {
        final double passes = Math.max(1L, this.used + this.followed + this.late + this.changed);
        final String line = String.format(java.util.Locale.ROOT, "plan made ahead: used %d, with new ones behind it %d, not ready %d, withdrawn %d, somebody has moved %d; for each the main thread %.1f us, the other one %.1f us", this.used, this.followed, this.late,
            this.withdrawn, this.changed, this.nanos / passes / 1e3, this.otherNanos / passes / 1e3);
        final StringBuilder reasons = new StringBuilder("; reasons (1 card, 2 gone, 4 links, 8 closed, 16 new):");
        for (int i = 0; i < this.why.length; ++i) {
            if (this.why[i] != 0) {
                reasons.append(' ').append(i).append(':').append(this.why[i]);
            }
            this.why[i] = 0;
        }
        reasons.append(", cards changed ").append(this.changedCards);
        this.changedCards = 0L;
        this.used = this.followed = this.late = this.withdrawn = this.changed = this.nanos = this.otherNanos = 0L;
        return line + reasons;
    }
}
