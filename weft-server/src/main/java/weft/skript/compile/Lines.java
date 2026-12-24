package weft.skript.compile;

import java.util.List;
import weft.skript.Name;

/** The lines of a trigger, of a function or of the body of a loop, for {@link Sight}. */
final class Lines {

    static final Object OVER = new Object();
    private static final LoopRun[] NO_RUNS = {};

    enum Kind { GO, EFFECT, IF, LIST, TIMES, EXIT, RETURN, STOP, ITEMS }

    /** One line. */
    static final class Line {
        final Object item;
        Kind kind = Kind.STOP;
        Part part;
        /** The name of the list of a loop. */
        Part.Title title;
        /** What comes after it; for a condition that is true, and for a loop with another value. */
        Line then;
        Line otherwise;
        /** Loops that end here. */
        List<?> ends = List.of();
        /** A loop that this look runs, while it does. */
        int at;

        Line(final Object item) {
            this.item = item;
        }
    }

    final Line first;
    /** Reaching this line again is the end; null for a whole trigger. */
    final Line last;
    final int locals;
    /** Where the parameters of a function go, below zero if nobody asks for them. */
    final int[] parameters;
    final int loops;
    /** Whether a function of a script is called. */
    final boolean calls;
    /** Whether items are looked at. That takes so long that it is worth to look whether it can be left out. */
    final boolean items;
    /** The local variables that get a value. */
    final java.util.Set<String> written;

    Lines(final Line first, final Line last, final int locals, final int[] parameters, final int loops, final boolean calls, final boolean items, final java.util.Set<String> written) {
        this.first = first;
        this.last = last;
        this.locals = locals;
        this.parameters = parameters;
        this.loops = loops;
        this.calls = calls;
        this.items = items;
        this.written = written;
    }

    /** For the log: where the last look was when it ended. */
    private Line at;

    String stoppedAt() {
        if (this.at == null) {
            return "?";
        }
        return this.at.kind + " " + this.at.item;
    }

    /** What the lines give back, {@link #OVER} if they come to the end without. Thrown out of at the first effect. */
    Object run(final Sight sight) {
        final LoopRun[] outer = sight.runs;
        final LoopRun[] runs = this.loops == 0 ? NO_RUNS : new LoopRun[this.loops];
        final Line[] running = this.loops == 0 ? null : new Line[this.loops];
        sight.runs = runs;
        try {
            Line line = this.first;
            while (line != null && line != this.last) {
                sight.step();
                this.at = line;
                switch (line.kind) {
                    case GO -> line = line.then;
                    case EFFECT -> {
                        line.part.of(sight);
                        line = line.then;
                    }
                    case IF -> line = line.part.holds(sight) ? line.then : line.otherwise;
                    case LIST, TIMES, ITEMS -> {
                        if (runs[line.at] == null) {
                            if (line.kind == Kind.LIST) {
                                sight.list(line.title.name(sight));
                            } else if (line.kind == Kind.ITEMS) {
                                sight.items(Carried.ALL);
                            }
                            runs[line.at] = sight.hands.start(line.item, sight.event);
                            running[line.at] = line;
                        }
                        if (LoopRun.next(runs[line.at])) {
                            line = line.then;
                        } else {
                            this.end(sight, runs, line);
                            line = line.otherwise;
                        }
                    }
                    case EXIT -> {
                        for (final Object loop : line.ends) {
                            Line found = null;
                            for (final Line one : running) {
                                if (one != null && one.item == loop) {
                                    found = one;
                                }
                            }
                            if (found == null) {
                                throw Sight.STOP;
                            }
                            this.end(sight, runs, found);
                        }
                        if (line.then == null && this.last != null) {
                            throw Sight.STOP;
                        }
                        line = line.then;
                    }
                    case RETURN -> {
                        final Object value = line.part.of(sight);
                        return value;
                    }
                    case STOP -> throw Sight.STOP;
                }
            }
            if (line != this.last) {
                // out of the loop
                throw Sight.STOP;
            }
            return OVER;
        } finally {
            for (int i = this.loops - 1; i >= 0; --i) {
                if (runs[i] != null) {
                    this.end(sight, runs, running[i]);
                }
            }
            sight.runs = outer;
        }
    }

    private void end(final Sight sight, final LoopRun[] runs, final Line line) {
        final LoopRun run = runs[line.at];
        if (run != null) {
            runs[line.at] = null;
            sight.hands.end(line.item, run);
        }
    }
}
