package weft.net;

import io.netty.util.internal.PlatformDependent;
import java.util.AbstractQueue;
import java.util.Collection;
import java.util.Iterator;
import java.util.Queue;
import weft.area.Areas;
import weft.area.Here;

/**
 * The tasks of one event loop, in Netty's own queue. If the thread that adds a task has written to its {@link Tape} since the last one,
 * a task comes first that reads it up to there. So what a thread sends on the tape and what it sends as a task
 * reach a player in the order in which it was sent.
 */
final class LoopQueue extends AbstractQueue<Runnable> {

    private final Queue<Runnable> tasks;
    final TapeReader reader = new TapeReader(this);
    /** Who takes the tasks out, for a test. */
    Thread consumer;

    LoopQueue(final int maxCapacity) {
        this.tasks = maxCapacity == Integer.MAX_VALUE ? PlatformDependent.newMpscQueue() : PlatformDependent.newMpscQueue(maxCapacity);
    }

    @Override
    public boolean offer(final Runnable task) {
        final Here here = Here.orNull();
        // While areas run, the tapes of the others grow all the time, and nothing that this one sends has to wait for it.
        final Tape own = here == null ? null : here.ofAreaThread ? here.turn.tape : here.turn.tape == null && here.area != null && Areas.isAsking() ? Tape.MAIN : null;
        return (own == null ? this.noteAll() : this.note(this.reader.cursors[own.index])) && this.tasks.offer(task);
    }

    /** What is on the tapes now is read before everything that comes into the queue after this. */
    boolean noteAll() {
        for (final TapeReader.Cursor cursor : this.reader.cursors) {
            if (!this.note(cursor)) {
                return false;
            }
        }
        return true;
    }

    private boolean note(final TapeReader.Cursor cursor) {
        final long head = cursor.tape.head();
        if (head != cursor.noted) {
            if (!this.tasks.offer(() -> this.reader.read(cursor, head))) {
                return false;
            }
            cursor.noted = head; // not earlier: another thread that sees it relies on the task being there
        }
        return true;
    }

    @Override
    public Runnable poll() {
        final Runnable task = this.tasks.poll();
        if (this.consumer == null && task != null) {
            this.consumer = Thread.currentThread();
        }
        return task;
    }

    @Override
    public Runnable peek() {
        return this.tasks.peek();
    }

    @Override
    public boolean isEmpty() {
        return this.tasks.isEmpty();
    }

    @Override
    public int size() {
        return this.tasks.size();
    }

    @Override
    public Iterator<Runnable> iterator() {
        return this.tasks.iterator();
    }

    @Override
    public boolean remove(final Object task) {
        return this.tasks.remove(task);
    }

    @Override
    public boolean contains(final Object task) {
        return this.tasks.contains(task);
    }

    @Override
    public boolean removeAll(final Collection<?> tasks) {
        return this.tasks.removeAll(tasks);
    }

    @Override
    public void clear() {
        this.tasks.clear();
    }
}
