package weft.world;

import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import weft.Switch;
import weft.area.Area;
import weft.area.Crew;
import weft.entity.PlayerIndex;
import weft.spawn.SpawnLoop;
import weft.state.TurnState;

/**
 * What the chunk loop of a crowded area needs before it begins, done by another thread while the server thread still has the scheduled ticks and the chunks for the players to do.
 *
 * <p>Before the loop each player gets his mob counts, and his marks in the {@link TickTable} follow him: which chunks tick, where mobs may appear, what is full for him. That depends on nothing but where he
 * stands and what is counted around him, and both stay as they are until the loop. So it does not matter when it is done or by whom: the marks are the same in the end. If something of it does change after
 * all ({@link Area#playerMarks} says so), the server thread goes through the players again at the loop, and the marks follow what is different.</p>
 *
 * <p>Until the server thread takes the table back ({@link #take}) it belongs to the other thread. What the scheduled ticks tell the table waits, see {@link TickTable#isLent}.</p>
 */
public final class LoopAhead implements Runnable {

    /** The same marks, and so the same mobs and random ticks as without it. */
    public static final Switch SWITCH = Switch.of("loop.ahead", true);

    private static final Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    private static final int NOTHING = 0;
    private static final int OFFERED = 1;
    private static final int TAKEN = 2;
    private static final int OVER = 3;
    private static final int LOG_EVERY = Integer.getInteger("weft.loop.ahead.log", 0);
    /** With fewer helpers nothing is done ahead: the only one has the plan of the turns to make, and the tracker waits for it. That costs more than the loop saves. */
    private static final int LEAST = Integer.getInteger("weft.loop.ahead.threads", 2);

    /** The one whose table is lent. There is one at a time, as crowded areas run one after the other. Server thread. */
    @Nullable private static LoopAhead lent;

    private final Area area;
    private final TickTable table;
    private final AtomicInteger state = new AtomicInteger();
    private volatile boolean stopped;

    // written before the state is, read after it
    private List<ServerPlayer> players = List.of();
    /** So many of them have been counted, and so many have their marks. */
    private int counted;
    private int marked;
    @Nullable private Throwable failure;
    /** Whether mobs can appear in this tick. Else only the chunks that tick are marked. */
    private boolean spawns;

    /** Of the server thread: what the marks were made from. */
    private int marks;
    private int counts;

    // for the log
    private long ticks;
    private long offered;
    private long late;
    private long part;
    private long stale;
    private long waited;
    private long nanos;

    LoopAhead(final Area area, final TickTable table) {
        this.area = area;
        this.table = table;
    }

    /** Whether the marks are made in one pass over the players, by whoever it is. Whoever runs the area. */
    public static boolean isOn(@Nullable final TickTable table) {
        return SWITCH.on() && PlayerIndex.SWITCH.enabled() && table != null && table.isOfArea();
    }

    // ---- the server thread

    /** When all connections are known and before the scheduled ticks. Nothing if the area is not crowded, or if there is no thread for it. */
    public static void begin(final Area area) {
        if (area.crowded && area.route.sharesFront() && isOn(area.table()) && Crew.threads().length >= LEAST && Crew.teamSize() > 1 && area.level.getChunkSource().weft$areasTick()) {
            area.table().ahead().offer();
        }
    }

    /** When a crowded area is done. If an error has kept it from its loop, the table is still lent. */
    public static void end(final Area area) {
        if (area.table() != null && area.table().isLent()) {
            area.table().ahead().take();
            area.table().ahead().players = List.of();
            area.table().ahead().state.set(NOTHING);
        }
    }

    /**
     * Server thread, before it takes the lock of the lists of who is near which chunk to take somebody out of them: it waits for the other thread then, and that one may just want this lock to look him up.
     */
    public static void beforeLeaving() {
        if (Crew.isOwner() && lent != null) {
            lent.take();
        }
    }

    private void offer() {
        this.spawns = this.area.level.getChunkSource().weft$spawnsIn(this.area);
        if (this.spawns && !this.area.spawnLoop().mayMarkAhead()) {
            return;
        }
        this.players = this.area.players();
        this.counted = this.marked = 0;
        this.failure = null;
        this.stopped = false;
        ++this.area.playerMarks; // what was marked in the last tick is not right for the counts of this one
        this.marks = this.area.playerMarks;
        this.counts = this.area.level.weft$mobLedger.changes();
        this.table.lend(true);
        lent = this;
        this.state.set(OFFERED);
        ++this.offered;
        Crew.aside(this, 1);
    }

    /** The table belongs to the caller again, and nobody else is at it. */
    void take() {
        if (!this.table.isLent()) {
            return;
        }
        if (this.state.compareAndSet(OFFERED, NOTHING)) {
            ++this.late;
        } else {
            this.stopped = true;
            final long start = System.nanoTime();
            while (this.state.get() == TAKEN) {
                Thread.onSpinWait();
            }
            this.waited += System.nanoTime() - start;
        }
        this.table.lend(false);
        lent = null;
        if (this.failure != null) {
            LOGGER.error("The marks of the players could not be made ahead", this.failure);
            this.failure = null;
            ++this.area.playerMarks;
        }
    }

    /** At the loop: afterwards all players of the area have been counted and have their marks. By whoever runs the area. */
    public void finish(final SpawnLoop spawning, final boolean spawns) {
        this.take();
        this.spawns = spawns;
        final boolean sameLimits = !spawns || spawning.areLimitsAsMarked(); // reads them, for findFull
        final boolean begun = this.players == this.area.players() && this.state.get() == OVER;
        final int counted = begun ? this.counted : 0;
        // somebody has come or gone: whom the other thread has counted is not counted from the beginning a second time
        final Set<ServerPlayer> known = !begun && spawns && this.state.get() == OVER ? new ReferenceOpenHashSet<>(this.players.subList(0, this.counted)) : Set.of();
        int marked = begun ? this.marked : 0;
        if (begun && (this.marks != this.area.playerMarks || this.counts != this.area.level.weft$mobLedger.changes() || !sameLimits)) {
            ++this.stale;
            for (int i = 0; spawns && i < counted; ++i) {
                this.area.level.weft$mobLedger.countAgain(this.players.get(i));
            }
            marked = 0;
        }
        ++this.ticks;
        this.part += marked;
        this.state.set(NOTHING);
        this.players = this.area.players();
        if (counted == 0) {
            ++this.area.playerMarks;
        }
        for (int i = marked; i < this.players.size(); ++i) {
            final ServerPlayer player = this.players.get(i);
            final boolean again = known.contains(player);
            if (again) {
                this.area.level.weft$mobLedger.countAgain(player);
            }
            this.mark(spawning, player, i >= counted && !again);
        }
        if (spawns) {
            spawning.haveMarked();
        }
        this.players = List.of();
        if (LOG_EVERY != 0 && this.ticks % LOG_EVERY == 0) {
            LOGGER.info(this.describe());
        }
    }

    // ---- any thread

    @Override
    public void run() {
        if (!this.state.compareAndSet(OFFERED, TAKEN)) {
            return;
        }
        final long start = System.nanoTime();
        final TurnState turn = TurnState.now();
        turn.area = this.area.areaState();
        try {
            final SpawnLoop spawning = this.area.spawnLoop();
            final List<ServerPlayer> players = this.players;
            for (int i = 0; i < players.size() && !this.stopped; ++i) {
                this.counted = i + 1;
                this.mark(spawning, players.get(i), true);
                this.marked = i + 1;
            }
        } catch (final Throwable thrown) {
            this.failure = thrown;
        } finally {
            turn.area = null;
            this.nanos += System.nanoTime() - start;
            this.state.set(OVER);
        }
    }

    private void mark(final SpawnLoop spawning, final ServerPlayer player, final boolean counts) {
        if (!this.spawns) {
            this.area.level.moonrise$getNearbyPlayers().weft$visitAround(player, this.table::markTicks);
            return;
        }
        if (counts) {
            this.area.level.weft$mobLedger.countInArea(player);
        }
        this.area.level.getChunkSource().weft$giveSpawnRange(player);
        spawning.findFull(player);
        this.area.level.moonrise$getNearbyPlayers().weft$visitAround(player, this.table::mark);
    }

    private String describe() {
        final double ticks = Math.max(1L, this.ticks);
        final String line = String.format(Locale.ROOT, "[loopahead] %s: %d ticks, offered %d, not begun %d, something changed %d, players marked ahead %.1f of %d, waited %.1f us, the other thread %.1f us", this.area, this.ticks,
            this.offered, this.late, this.stale, this.part / ticks, this.area.players().size(), this.waited / ticks / 1e3, this.nanos / ticks / 1e3);
        this.ticks = this.offered = this.late = this.stale = this.part = this.waited = this.nanos = 0L;
        return line;
    }
}
