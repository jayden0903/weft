package weft.team;

import java.util.Arrays;
import weft.area.Crew;
import weft.entity.EntityAhead;

/**
 * What the threads of a team do between the call that wakes them and their first turn: each reads the entities that it is going to have, so that they are in its cache. In a tick of 50 ms, in which the
 * cores do other things or sleep, all of them have left it, and a first turn takes three times as long as a later one.
 *
 * <p>Only reads, while the main thread may still write: whatever is found is not used.</p>
 */
final class Warming implements Crew.Waiting {

    private static final int BATCH = 8;
    private static final int LINE = 32;

    private Cards cards;
    private int threads;
    private int[] done = {};

    /** Main thread, before the threads are woken. */
    void begin(final Cards cards, final int threads) {
        if (this.done.length < (threads + 1) * LINE) {
            this.done = new int[(threads + 1) * LINE];
        }
        Arrays.fill(this.done, 0);
        this.cards = cards;
        this.threads = threads;
    }

    /** Nobody may stay in memory for this. */
    void end() {
        this.cards = null;
    }

    @Override
    public boolean next(final int slot) {
        final Cards cards = this.cards;
        final int[] done = this.done;
        if (cards == null || (slot + 1) * LINE >= done.length) {
            return false;
        }
        final int[] order = cards.order;
        final int count = Math.min(cards.ordered, order.length);
        final int threads = this.threads;
        final int first = (int)((long)count * slot / threads);
        final int end = (int)((long)count * (slot + 1) / threads);
        final int from = first + done[(slot + 1) * LINE];
        if (from >= end) {
            return false;
        }
        final int to = Math.min(end, from + BATCH);
        EntityAhead.readShare(cards.entities, order, from, to, end, from != first);
        done[(slot + 1) * LINE] += to - from;
        return true;
    }
}
