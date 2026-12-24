package weft.skript.code.ch.njol.skript.lang;

import java.util.Map;
import org.bukkit.event.Event;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.compile.LoopRun;
import weft.skript.code.ch.njol.skript.sections.SecLoop;

public abstract class LoopSection {

    protected transient Map<Event, Long> currentLoopCounter;

    private native long weft$getLoopCounter(Event event);

    @Add
    public void weft$count(final LoopRun run) {
        this.currentLoopCounter.put(run.event, run.counter);
    }

    @Replace
    public long getLoopCounter(final Event event) {
        if (((Object) this) instanceof final SecLoop loop) {
            final LoopRun run = LoopRun.of(loop.weft$run, event);
            if (run != null) {
                return run.counter;
            }
        }
        return this.weft$getLoopCounter(event);
    }
}
