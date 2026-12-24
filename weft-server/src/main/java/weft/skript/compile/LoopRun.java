package weft.skript.compile;

import com.google.common.collect.PeekingIterator;
import java.util.Iterator;
import org.bukkit.event.Event;

/** One run of a loop. The loop holds it only while it runs, on the main thread. */
public final class LoopRun {

    public final Event event;
    /** What the loop held before, if it runs inside of itself. */
    public final LoopRun outer;
    public final Iterator<?> values;
    public Object current;
    public Object previous;
    public long counter;
    /** The next value, if somebody has asked for it already. */
    public Object ahead;

    public LoopRun(final Event event, final LoopRun outer, final Iterator<?> values) {
        this.event = event;
        this.outer = outer;
        this.values = values;
    }

    /** Whether there is another value, which is the current one then. */
    public static boolean next(final LoopRun run) {
        if (run == null) {
            return false;
        }
        final Object ahead = run.ahead;
        if (ahead == null && !run.values.hasNext()) {
            return false;
        }
        run.previous = run.current;
        run.current = ahead == null ? run.values.next() : ahead;
        run.ahead = null;
        ++run.counter;
        return true;
    }

    /** What Skript's getNext gives. */
    public Object peek() {
        if (!this.values.hasNext()) {
            return null;
        }
        return this.values instanceof final PeekingIterator<?> peeking ? peeking.peek() : (this.ahead = this.values.next());
    }

    /** The run for this event, null if the loop runs in Skript's own way. */
    public static LoopRun of(final LoopRun innermost, final Event event) {
        LoopRun run = innermost;
        while (run != null && run.event != event) {
            run = run.outer;
        }
        return run;
    }
}
