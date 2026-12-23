package weft.player;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import net.minecraft.world.scores.ScoreAccess;
import net.minecraft.world.scores.ScoreHolder;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;
import org.bukkit.craftbukkit.scoreboard.CraftScoreboard;
import weft.Switch;
import weft.Verify;

/**
 * The scoreboards that count something, by what they count. Every player counts at least four things in every tick, and
 * every board of a plugin that has ever counted anything was asked about each of them.
 *
 * <p>A board is entered for a criterion when it gets its first objective for it and is never taken out, like the lists
 * in {@link Scoreboard}. Like there, a board that nobody uses any more is forgotten.</p>
 */
public final class BoardIndex {

    public static final Switch SWITCH = Switch.of("boardindex", true);

    private static int registered; // under the lock

    /** One registered board. The order is the one in which the boards were registered. */
    public record Entry(int order, WeakReference<CraftScoreboard> board) {
    }

    private BoardIndex() {
    }

    /** The server starts to ask this board when a player counts something. */
    public static synchronized void register(final CraftScoreboard board, final Scoreboard handle) {
        if (SWITCH.enabled() && handle.weft$entry == null) {
            handle.weft$entry = new Entry(registered++, new WeakReference<>(board));
            for (final ObjectiveCriteria criteria : handle.weft$criteria()) {
                add(criteria, handle.weft$entry);
            }
        }
    }

    /** A board that is registered got its first objective for the criterion. Plugins do this on other threads. */
    public static synchronized void add(final ObjectiveCriteria criteria, final Entry added) {
        final List<Entry> entries = new ArrayList<>();
        boolean inserted = false;
        if (criteria.weft$boards != null) {
            for (final Entry entry : criteria.weft$boards) {
                if (entry == added) {
                    return;
                }
                if (!inserted && entry.order > added.order) {
                    entries.add(added);
                    inserted = true;
                }
                if (entry.board.get() != null) {
                    entries.add(entry);
                }
            }
        }
        if (!inserted) {
            entries.add(added);
        }
        criteria.weft$boards = entries.toArray(new Entry[0]);
    }

    /** What {@code CraftScoreboardManager.forAllObjectives} does. */
    public static void forAllObjectives(final ObjectiveCriteria criteria, final ScoreHolder holder, final Consumer<ScoreAccess> consumer) {
        final Entry[] entries = criteria.weft$boards;
        if (entries != null) {
            for (final Entry entry : entries) {
                final CraftScoreboard board = entry.board.get();
                if (board != null) {
                    board.weft$handle().forAllObjectives(criteria, holder, consumer);
                }
            }
        }
    }

    /** Verify mode: whether the index has the boards with this criterion, in this order. */
    public static void verify(final ObjectiveCriteria criteria, final Iterable<CraftScoreboard> all) {
        final List<CraftScoreboard> expected = new ArrayList<>();
        for (final CraftScoreboard board : all) {
            if (board.weft$handle().weft$criteria().contains(criteria)) {
                expected.add(board);
            }
        }
        final List<CraftScoreboard> found = new ArrayList<>();
        final @Nullable Entry[] entries = criteria.weft$boards;
        for (final Entry entry : entries == null ? new Entry[0] : entries) {
            final CraftScoreboard board = entry.board.get();
            if (board != null) {
                found.add(board);
            }
        }
        Verify.check("boardindex", found.equals(expected), () -> criteria.getName() + " " + found.size() + " boards, " + expected.size() + " expected");
    }
}
