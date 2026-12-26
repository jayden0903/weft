package weft.world;

import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import javax.annotation.Nullable;
import weft.Switch;
import weft.Timings;
import weft.area.Area;
import weft.area.Beside;
import weft.area.Crew;

/**
 * Which chunks the players of a crowded area load, keep and get in this tick, by several threads. Paper goes through the players once, and for each of them it looks what has arrived, writes his tickets and
 * sends his chunks. What a player gets depends only on himself and on the chunks that are there, and as areas run no chunk comes or goes before they are done: so several threads can find that out, one player each.
 * They write only what belongs to him.
 *
 * <p>What the rest of the server hears of it follows in the order of the players:</p>
 * <ul>
 * <li>who gets which chunk, by the main thread, before anybody looks at the entities that they see;</li>
 * <li>the tickets, by one thread while the main thread goes on, see {@link TicketTurn}.</li>
 * </ul>
 *
 * <p>A player for whom the squares around him have to be drawn again, or who gets a chunk that is not finished yet, needs the main thread. Then it does the second part for everybody, tickets
 * included.</p>
 *
 * <p>The main thread waits for the first part. Other work that only reads the players can be done meanwhile ({@link #along}).</p>
 */
public final class LoaderPass extends Beside {

    /** What there is to do for a player when his part is found out. */
    public static final int TICKETS = 1;
    public static final int CHUNKS = 2;
    /** One of the chunks needs the main thread, and those after it have to wait. */
    public static final int UNFINISHED = 4;
    /** Nothing was done: the main thread does all of it. */
    public static final int ITSELF = 8;

    /** The loader of a player. */
    public interface One {

        /** Any thread. Returns what is left to do. */
        int weft$decide(long time);

        /** Main thread: tells the server about the chunks that he gets. */
        void weft$tellChunks();

        /** Any thread, one after the other: his tickets. */
        void weft$writeTickets();

        /** Main thread: his tickets up to those that his chunks have to wait for, the chunks, the ones that nobody but this thread can send, and the rest of his tickets. */
        void weft$finishChunks();

        /** Main thread: everything, as Paper does it. */
        void weft$tickAlone(long time);
    }

    /** Only for a crowd with several threads. It belongs together with {@code crowd.expiry} and {@code crowd.along}. */
    private static final Switch SWITCH = Switch.of("crowd.loader", true);

    /** Whether the server thread waits for passes in which nobody may do anything long. */
    public static boolean isOn() {
        return SWITCH.on();
    }

    /** For fewer players it is not worth it. */
    private static final int LEAST = Integer.getInteger("weft.loader.least", 24);
    /** So many players are one piece. */
    private static final int GRAIN = Integer.getInteger("weft.loader.grain", 12);

    /** What is done along with the next pass, or after the loop over the players if there is none. Main thread. */
    private static final List<Runnable> ALONG = new ArrayList<>();
    private static final List<Runnable> NEEDED = new ArrayList<>();
    // for the log
    private static long passes;
    private static long whole; // in which the main thread had to do the second part
    private static long idle; // nobody had anything to do

    /** The players of one piece, and what is left to do for them. */
    private final class Decision extends Piece {

        private final int from;
        private final int to;
        private final One[] left;
        private final byte[] what;
        private int size;
        private int all;
        private long took;
        private int by;

        private Decision(final int from, final int to) {
            this.from = from;
            this.to = to;
            this.left = new One[to - from];
            this.what = new byte[to - from];
        }

        @Override
        protected void run(final int slot) {
            final long start = Timings.start();
            for (int i = this.from; i < this.to; ++i) {
                final One player = LoaderPass.this.players.apply(i);
                final int what = player == null ? 0 : player.weft$decide(LoaderPass.this.time);
                if (what != 0) {
                    this.left[this.size] = player;
                    this.what[this.size++] = (byte)what;
                    this.all |= what;
                }
            }
            this.took = Timings.start() - start;
            this.by = slot;
        }
    }

    private static final class Along extends Piece {

        private final Runnable task;
        private long took;

        private Along(final Runnable task) {
            this.task = task;
        }

        @Override
        protected void run(final int slot) {
            final long start = Timings.start();
            this.task.run();
            this.took = Timings.start() - start;
        }
    }

    @Nullable
    private final ChunkHolderManager holders; // null in a test
    private IntFunction<? extends One> players;
    private long time;
    private Decision[] decisions = {};

    private LoaderPass(final Area area, @Nullable final ChunkHolderManager holders, final int players) {
        super(area, players / GRAIN + 4);
        this.holders = holders;
    }

    // ---- main thread

    /**
     * Before the loop over the players of an area.
     *
     * @return null if the main thread goes through the players itself
     */
    @Nullable
    public static LoaderPass begin(final Area area, @Nullable final ChunkHolderManager holders, final int players) {
        return SWITCH.on() && area.route.sharesFront() ? open(area, holders, players) : null;
    }

    /** {@link #begin}, whether that is switched on or not. */
    @Nullable
    public static LoaderPass open(final Area area, @Nullable final ChunkHolderManager holders, final int players) {
        if (players < LEAST || !Crew.isOwner() || Crew.parallelism() == 1
            || PlayerChunkUnloadEvent.getHandlerList().getRegisteredListeners().length != 0) { // one could move somebody who comes later
            return null;
        }
        return new LoaderPass(area, holders, players);
    }

    /**
     * Something that reads the players of the area and writes only what the main thread does not look at before the loop over the players is over. It is done by then, by any thread.
     *
     * @param needed whether the main thread does it if there is no pass
     */
    public static void along(final Runnable task, final boolean needed) {
        ALONG.add(task);
        if (needed) {
            NEEDED.add(task);
        }
    }

    /** After the loop over the players: what no pass has done. */
    public static void endAlong() {
        for (int i = 0; i < NEEDED.size(); ++i) {
            NEEDED.get(i).run();
        }
        NEEDED.clear();
        ALONG.clear();
    }

    /**
     * All players, by their place in the list. When this returns everybody has what he gets, and the tickets are written or on their way.
     *
     * @return false if nothing has happened, and the main thread goes through the players itself
     */
    public boolean run(final int count, final IntFunction<? extends One> players, final long time) {
        if (!Crew.beside(this)) {
            return false;
        }
        try {
            for (int i = 0; i < ALONG.size(); ++i) {
                this.add(new Along(ALONG.get(i))); // first: they take longer than the others
            }
            ALONG.clear();
            NEEDED.clear();
            this.players = players;
            this.time = time;
            this.decisions = new Decision[(count + GRAIN - 1) / GRAIN];
            for (int i = 0; i < this.decisions.length; ++i) {
                this.add(this.decisions[i] = new Decision(i * GRAIN, Math.min(count, (i + 1) * GRAIN)));
            }
            this.close();
            long since = Timings.start();
            this.takePart();
            Timings.end(Timings.Phase.X_L_TAKES, since);
            since = Timings.start();
            this.finish();
            Timings.end(Timings.Phase.X_L_WAITS, since);
        } finally {
            final long since = Timings.start();
            this.leave();
            Timings.end(Timings.Phase.X_L_LEAVES, since);
        }
        if (weft.Weft.TIMINGS) {
            this.count();
        }
        final long tells = Timings.start();
        int all = 0;
        for (final Decision decision : this.decisions) {
            all |= decision.all;
        }
        ++passes;
        if (all == 0) {
            ++idle;
        } else if ((all & (UNFINISHED | ITSELF)) != 0) {
            ++whole;
            this.alone();
        } else {
            if ((all & TICKETS) != 0) {
                TicketTurn.begin(this.area, this.holders, this::writeTickets);
            }
            if ((all & CHUNKS) != 0) {
                this.tellChunks();
            }
        }
        Timings.end(Timings.Phase.X_L_TELLS, tells);
        return true;
    }

    /** What the pieces took, whoever did them. */
    private void count() {
        long along = 0L;
        long longest = 0L;
        for (int i = 0; i < this.size() - this.decisions.length; ++i) {
            along += ((Along)this.piece(i)).took;
            longest = Math.max(longest, ((Along)this.piece(i)).took);
        }
        long decide = 0L;
        long helped = 0L;
        for (final Decision decision : this.decisions) {
            decide += decision.took;
            helped += decision.by == 0 ? 0L : decision.took;
            longest = Math.max(longest, decision.took);
        }
        final long now = System.nanoTime();
        Timings.end(Timings.Phase.X_L_ALONG, now - along);
        Timings.end(Timings.Phase.X_L_DECIDE, now - decide);
        Timings.end(Timings.Phase.X_L_HELPED, now - helped);
        Timings.end(Timings.Phase.X_L_LONGEST, now - longest);
    }

    /** Whether the main thread had nothing to do for a player that could change more than his chunks. */
    public boolean wasPlain() {
        for (final Decision decision : this.decisions) {
            if ((decision.all & (UNFINISHED | ITSELF)) != 0) {
                return false;
            }
        }
        return true;
    }

    private void tellChunks() {
        for (final Decision decision : this.decisions) {
            if ((decision.all & CHUNKS) != 0) {
                for (int i = 0; i < decision.size; ++i) {
                    if ((decision.what[i] & CHUNKS) != 0) {
                        decision.left[i].weft$tellChunks();
                    }
                }
            }
        }
    }

    /** Any thread. */
    private void writeTickets() {
        for (final Decision decision : this.decisions) {
            if ((decision.all & TICKETS) != 0) {
                for (int i = 0; i < decision.size; ++i) {
                    if ((decision.what[i] & TICKETS) != 0) {
                        decision.left[i].weft$writeTickets();
                    }
                }
            }
        }
    }

    private void alone() {
        TicketTurn.over(); // those that have run out come before
        for (final Decision decision : this.decisions) {
            for (int i = 0; i < decision.size; ++i) {
                final One player = decision.left[i];
                final int what = decision.what[i];
                if ((what & ITSELF) != 0) {
                    player.weft$tickAlone(this.time);
                } else if ((what & UNFINISHED) != 0) {
                    player.weft$finishChunks();
                } else {
                    if ((what & CHUNKS) != 0) {
                        player.weft$tellChunks();
                    }
                    if ((what & TICKETS) != 0) {
                        player.weft$writeTickets();
                    }
                }
            }
        }
    }

    /** For the log. */
    public static String report() {
        return "chunk loaders of crowds: " + passes + " passes, nobody had anything to do in " + idle + ", the main thread was needed in " + whole + "; " + TicketTurn.report();
    }
}
