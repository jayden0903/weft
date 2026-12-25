package weft.world;

import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.NewChunkHolder;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.area.Area;
import weft.area.Beside;
import weft.area.Crew;
import weft.area.Here;

/**
 * Tickets of chunks that one other thread writes while the main thread goes on: those that run out, before the areas, and those of the players of a crowd ({@link LoaderPass}).
 *
 * <p>Nobody else comes in between: before the main thread reads or writes a ticket of the same level itself all of them are written ({@link #beforeTickets}), and at the latest before other areas run or
 * entities have their turns ({@link #over}). So the tickets are written in the order in which the main thread would do it. A chunk that has to change its status because of them waits for the main thread, in
 * that order as well: it does that when the areas have begun or are done, with this as without.</p>
 */
public final class TicketTurn extends Beside {

    /** Off: the server thread takes out the tickets that run out itself. See {@link LoaderPass}. */
    private static final Switch EXPIRY = Switch.of("crowd.expiry", true);
    /** For less it is not worth it to wake a thread. */
    private static final long LEAST_NANOS = Long.getLong("weft.tickets.leastMicros", 20L) * 1_000L;

    /** Written by the main thread. There is one at a time. */
    @Nullable
    private static volatile TicketTurn open;
    // for the log
    private static long turns;
    private static long early; // somebody needed them before that was planned
    private static long expiries;

    /** Null in a test. */
    @Nullable
    private final ChunkHolderManager holders;
    /** The one that writes them, while it does so. */
    @Nullable
    private volatile Thread writer;
    private final List<NewChunkHolder> changed = new ArrayList<>();

    private TicketTurn(@Nullable final Area area, @Nullable final ChunkHolderManager holders) {
        super(area, 1);
        this.holders = holders;
    }

    /** The only piece. */
    private final class Tickets extends Piece {

        private final Runnable task;

        private Tickets(final Runnable task) {
            this.task = task;
        }

        @Override
        protected void run(final int slot) {
            TicketTurn.this.writer = Thread.currentThread();
            try {
                this.task.run();
            } finally {
                TicketTurn.this.writer = null;
            }
        }
    }

    // ---- main thread

    /**
     * Another thread does this, or the main thread itself when it needs the result and nobody has begun with it. Nobody is woken for it.
     *
     * @param task only writes tickets of this level, and what nobody else looks at until {@link #over}
     */
    public static void begin(@Nullable final Area area, @Nullable final ChunkHolderManager holders, final Runnable task) {
        over();
        final TicketTurn turn = new TicketTurn(area, holders);
        if (!Crew.beside(turn)) {
            task.run();
            return;
        }
        ++turns;
        open = turn;
        turn.add(turn.new Tickets(task));
        turn.close();
    }

    /**
     * The tickets of a level that run out in this tick, before its areas. Only where the last tick had a crowd: else the other threads sleep, and there are not many players.
     *
     * @param nanos how long that took lately
     * @return false if the main thread does it itself
     */
    public static boolean expire(final ChunkHolderManager holders, final long nanos, final Runnable task) {
        if (!EXPIRY.on() || nanos < LEAST_NANOS || Crew.parallelism() == 1 || !Crew.isOwner() || Crew.isBusy() || open != null) {
            return false;
        }
        begin(null, holders, task);
        if (!Crew.isHolding()) {
            Crew.hold(1);
        }
        ++expiries;
        return true;
    }

    /** All of them are written when this returns, and the main thread knows which chunks have to change their status. Nothing if there are none, for any other thread, and for the one that writes them. */
    public static void over() {
        final TicketTurn turn = open;
        if (turn != null && Crew.isOwner() && turn.writer != Thread.currentThread()) {
            turn.end();
        }
    }

    /** The same for one level, by whoever can not know whether there are any. Not with a lock of the chunk system: the other thread needs the same ones, and this one waits for it. */
    public static void beforeTickets(final ChunkHolderManager holders) {
        final TicketTurn turn = open;
        if (turn != null && turn.holders == holders && Crew.isOwner() && turn.writer != Thread.currentThread()) {
            if (Weft.VERIFY) {
                Verify.check("crowd.tickets.locks", Here.now().locks == 0, () -> "waits for tickets with a lock that whoever writes them needs");
            }
            ++early;
            turn.end();
        }
    }

    private void end() {
        try {
            this.finish();
        } finally {
            this.leave();
            open = null;
            if (!this.changed.isEmpty() && this.holders != null) {
                this.holders.weft$addChanged(this.changed);
            }
        }
    }

    // ---- hooks in the chunk system

    /** Chunks that have to change their status, whoever finds that out. Returns whether they are kept here because of who that is. */
    public static boolean keeps(final List<NewChunkHolder> changed) {
        final TicketTurn turn = open;
        if (turn == null || turn.writer != Thread.currentThread()) {
            return false;
        }
        turn.changed.addAll(changed);
        return true;
    }

    /** Verify mode, whenever a thread that ticks writes a ticket: there are none that come before it and are not written yet. */
    public static void verifyTicket(final ChunkHolderManager holders) {
        final TicketTurn turn = open;
        Verify.check("crowd.order.tickets", turn == null || turn.holders != holders || turn.writer == Thread.currentThread(), () -> "a ticket of " + Thread.currentThread().getName() + " overtakes others");
    }

    /** For the log. */
    public static String report() {
        return "tickets beside the main thread: " + turns + " times, " + expiries + " of them those that run out, needed early " + early;
    }
}
