package weft.net;

import io.netty.util.internal.PlatformDependent;
import java.util.AbstractQueue;
import java.util.Collection;
import java.util.Iterator;
import java.util.Queue;
import org.slf4j.LoggerFactory;
import weft.area.Areas;
import weft.area.Here;
import weft.lane.PluginChannels;

/**
 * The tasks of one event loop, in Netty's own queue. If the thread that adds a task has written to its {@link Tape} since the last one,
 * a task comes first that reads it up to there. So what a thread sends on the tape and what it sends as a task
 * reach a player in the order in which it was sent.
 */
final class LoopQueue extends AbstractQueue<Runnable> {

    // Weft start - heavy
    /**
     * An event loop that has just run out of tasks waits a moment for the next one before it sleeps. A plugin that puts an
     * event loop of its own in front of Netty's (a ProtocolLib that Weft does not know) hands over packet after packet, and
     * each of them would wake it up, which costs the server thread more than the packet itself. {@link LazySend} cannot
     * prevent that: it does not know what such an event loop does with a task.
     */
    private static final weft.Switch WAITS = weft.Switch.of("loopwait", true);
    private static final long PATIENCE = 20_000L; // ns
    /** Whether there is such a plugin. */
    private static volatile boolean single;

    private boolean waited; // the event loop only: nothing was taken out since
    // Weft end - heavy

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
        final Tape own = here == null ? null : here.ofAreaThread ? here.turn.tape : here.turn.tape == null && here.area != null && Areas.isAsking() && !PluginChannels.isSending() ? Tape.MAIN : null;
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

    /** The same for one tape. By any thread: when two do it at once, one of the tasks finds nothing left. */
    void note(final Tape tape) {
        this.note(this.reader.cursors[tape.index]);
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
        this.reader.flushLate();
        final Runnable task = this.tasks.poll();
        if (this.consumer == null && task != null) {
            this.consumer = Thread.currentThread();
        }
        if (task != null) this.waited = false; // Weft - heavy
        return task;
    }

    @Override
    public Runnable peek() {
        return this.tasks.peek();
    }

    // Weft start - heavy
    static void sendsSingly() {
        if (!single) {
            single = true;
            if (WAITS.enabled()) {
                LoggerFactory.getLogger("Weft").info("A plugin has its own event loop in front of the network threads: they wait {} us for the next packet before they sleep", PATIENCE / 1000L);
            }
        }
    }

    /** Netty asks this before it decides to sleep, while others still take the event loop for awake. The second time it has decided. */
    @Override
    public boolean isEmpty() {
        if (!this.tasks.isEmpty()) {
            return false;
        }
        if (this.waited || !single || Thread.currentThread() != this.consumer || !WAITS.on()) {
            return true;
        }
        this.waited = true;
        final long start = System.nanoTime();
        do {
            Thread.onSpinWait();
            if (!this.tasks.isEmpty()) {
                return false;
            }
        } while (System.nanoTime() - start < PATIENCE);
        return true;
    }
    // Weft end - heavy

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
