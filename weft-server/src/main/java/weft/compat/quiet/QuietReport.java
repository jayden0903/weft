package weft.compat.quiet;

import io.papermc.paper.event.entity.EntityMoveEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.MinecraftServer;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.RegisteredListener;

/**
 * What {@code /weft plugins} says: which types of packets and events are handed to listeners, how often in a tick, and who
 * would have to be read ({@link ReadListeners}) before Weft may leave these calls out.
 */
public final class QuietReport {

    private static final int ROWS = 12;

    /**
     * @param called for so many players, or so often
     * @param left   how many calls were left out
     * @param why    who or what keeps Weft from leaving out more
     */
    record Row(String name, long called, long left, List<String> why) {
    }

    /** How often events of one class were handed to listeners. Main thread. */
    private static final class Calls {
        long number;
        HandlerList handlers;
    }

    private static final Map<Class<?>, Calls> SEEN = new ConcurrentHashMap<>();
    private static final ClassValue<Calls> CALLS = new ClassValue<>() {
        @Override
        protected Calls computeValue(final Class<?> type) {
            final Calls calls = new Calls();
            if (type.getClassLoader() == Event.class.getClassLoader()) { // do not hold on to the classes of a plugin
                SEEN.put(type, calls);
            }
            return calls;
        }
    };
    private static int since; // tick of the last report

    private QuietReport() {
    }

    /** Main thread: an event is about to be handed to at least one listener. */
    public static void count(final Event event, final HandlerList handlers) {
        final Calls calls = CALLS.get(event.getClass());
        ++calls.number;
        calls.handlers = handlers;
    }

    static String name(final RegisteredListener listener) {
        return listener.getPlugin().getName() + " (" + listener.getListener().getClass().getName() + ")";
    }

    /** Main thread. Begins to count anew. */
    public static List<String> describe() {
        final int now = MinecraftServer.currentTick;
        final double ticks = Math.max(1, now - since);
        since = now;
        final List<String> lines = new ArrayList<>();
        final List<Row> packets = new ArrayList<>();
        final QuietPackets latest = QuietPackets.latest();
        if (latest != null) {
            latest.report(packets);
        }
        lines.add(String.format(Locale.ROOT, "Calls per tick, %.0f ticks since the last look. A listener that Weft knows is left out where it has nothing to do.", ticks));
        lines.add(packets.isEmpty() ? "Packets: nobody listens with a ProtocolLib that Weft knows" : "Packets that somebody listens to, once for each player:");
        write(lines, packets, ticks, "in the way: ");

        final List<Row> events = new ArrayList<>();
        final RegisteredListener[] moves = EntityMoveEvent.getHandlerList().getRegisteredListeners();
        final Calls moveCalls = SEEN.get(EntityMoveEvent.class);
        if (moves.length != 0) {
            events.add(new Row("EntityMoveEvent", moveCalls == null ? 0L : moveCalls.number, QuietMoves.left, QuietMoves.unread(moves)));
        }
        QuietMoves.left = 0L;
        for (final Map.Entry<Class<?>, Calls> entry : SEEN.entrySet()) {
            final Calls calls = entry.getValue();
            if (entry.getKey() != EntityMoveEvent.class && calls.handlers != null) {
                events.add(new Row(entry.getKey().getSimpleName(), calls.number, 0L, QuietMoves.names(calls.handlers.getRegisteredListeners())));
            }
            calls.number = 0L;
        }
        lines.add("Events that somebody listens to:");
        write(lines, events, ticks, "listeners: ");
        return lines;
    }

    private static void write(final List<String> lines, final List<Row> rows, final double ticks, final String title) {
        rows.sort(Comparator.comparingLong((Row row) -> row.called + row.left).reversed());
        for (final Row row : rows.subList(0, Math.min(rows.size(), ROWS))) {
            if (row.called + row.left == 0L) {
                break;
            }
            final StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "  %s: %.1f calls", row.name, row.called / ticks));
            if (row.left != 0L) {
                line.append(String.format(Locale.ROOT, ", %.1f left out", row.left / ticks));
            }
            if (row.called != 0L && !row.why.isEmpty()) {
                line.append(", ").append(title).append(String.join(", ", row.why));
            }
            lines.add(line.toString());
        }
    }
}
