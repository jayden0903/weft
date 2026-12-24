package weft.skript.code.ch.njol.skript.sections;

import java.util.Iterator;
import java.util.Map;
import org.bukkit.event.Event;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.compile.LoopRun;
import weft.skript.code.ch.njol.skript.lang.Expression;
import weft.skript.code.ch.njol.skript.lang.KeyedIterableExpression;
import weft.skript.code.ch.njol.skript.lang.LoopSection;
import weft.skript.code.ch.njol.skript.lang.Variable;

/** The values of a loop that runs as Java code are asked for by expressions that do not. */
public class SecLoop extends LoopSection {

    protected Expression<?> expression;
    private transient Map<Event, Object> current;
    private transient Map<Event, Iterator<?>> iteratorMap;
    private transient Map<Event, Object> previous;
    protected boolean keyed;
    private Object nextValue;
    private boolean loopPeeking;

    /** The innermost run as Java code. */
    @Add
    public LoopRun weft$run;

    private native Object weft$getCurrent(Event event);

    private native Object weft$getPrevious(Event event);

    @Replace
    public Object getCurrent(final Event event) {
        final LoopRun run = LoopRun.of(this.weft$run, event);
        return run == null ? this.weft$getCurrent(event) : run.current;
    }

    @Replace
    public Object getPrevious(final Event event) {
        final LoopRun run = LoopRun.of(this.weft$run, event);
        return run == null ? this.weft$getPrevious(event) : run.previous;
    }

    private native Object weft$getNext(Event event);

    /** Loops with this in one of their lines run in the tree, but an addon may ask from where nobody has looked. */
    @Replace
    public Object getNext(final Event event) {
        final LoopRun run = LoopRun.of(this.weft$run, event);
        return run == null ? this.weft$getNext(event) : this.loopPeeking ? run.peek() : null;
    }

    /** Null if there is nothing to loop. */
    @Add
    public LoopRun weft$start(final Event event) {
        Iterator<?> values = this.keyed && this.expression instanceof final Variable<?> variable ? variable.weft$values(event) : null;
        if (values == null) {
            values = this.keyed ? ((KeyedIterableExpression<?>) this.expression).keyedIterator(event) : this.expression.iterator(event);
        }
        if (values == null || !values.hasNext()) {
            return null;
        }
        final LoopRun run = new LoopRun(event, this.weft$run, values);
        this.weft$run = run;
        return run;
    }

    @Add
    public void weft$end(final LoopRun run) {
        this.weft$run = run.outer;
    }

    /** From here on the loop runs in Skript's own way. */
    @Add
    public void weft$leave(final LoopRun run) {
        this.weft$run = run.outer;
        this.iteratorMap.put(run.event, run.values);
        this.current.put(run.event, run.current);
        this.previous.put(run.event, run.previous);
        if (run.ahead != null) {
            this.nextValue = run.ahead;
        }
        this.weft$count(run);
    }
}
