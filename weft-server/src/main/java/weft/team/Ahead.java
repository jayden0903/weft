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
    /** How many were known when it was begun. */
    private int interests;

    // counted
    long used;
    long late;
    long withdrawn;
    long changed;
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
        cards.isAsBefore(); // the cards of those that somebody has written: nobody else can say when that is over. Everything else is for the other thread
        this.plan.prepare(cards, cards.size, threads, part);
        this.member.reset();
        this.cards = cards;
        this.version = cards.version;
        this.threads = threads;
        this.interests = Interests.count();
        this.state.set(OFFERED);
        Crew.aside(this);
        this.nanos += System.nanoTime() - start;
    }

    @Override
    public void run() {
        if (!this.state.compareAndSet(OFFERED, TAKEN)) {
            return;
        }
        final long start = System.nanoTime();
        int end = FAILED;
        try {
            this.cards.sort();
            this.plan.enter(this.member);
            for (int piece = 0; piece < this.plan.pieceCount; ++piece) {
                this.plan.use(piece);
            }
            this.plan.link(this.member, this.threads);
            end = this.interests == Interests.count() ? DONE : FAILED;
        } catch (final Throwable thrown) { // the pass plans again, and if that fails too it is thrown there
            if (this.interests == Interests.count()) { // else somebody has searched for something new meanwhile, and the plan has no room for it
                LOGGER.error("A plan could not be made ahead", thrown);
            }
        } finally {
            this.otherNanos += System.nanoTime() - start;
            this.state.set(end);
        }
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
            ++this.changed;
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
        final double passes = Math.max(1L, this.used + this.late + this.changed);
        final String line = String.format(java.util.Locale.ROOT, "plan made ahead: used %d, not ready %d, withdrawn %d, somebody has moved %d; for each the main thread %.1f us, the other one %.1f us", this.used, this.late,
            this.withdrawn, this.changed, this.nanos / passes / 1e3, this.otherNanos / passes / 1e3);
        this.used = this.late = this.withdrawn = this.changed = this.nanos = this.otherNanos = 0L;
        return line;
    }
}
