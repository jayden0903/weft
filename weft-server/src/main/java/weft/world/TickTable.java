package weft.world;

import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.common.misc.NearbyPlayers;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import com.destroystokyo.paper.event.entity.PlayerNaturallySpawnCreaturesEvent;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.chunk.LevelChunk;
import weft.MainEpoch;
import weft.Switch;
import weft.Timings;
import weft.Verify;
import weft.Weft;
import weft.area.Area;
import weft.area.Crew;
import weft.area.Here;
import weft.lane.Lane;
import weft.ai.StateFacts;
import weft.spawn.SpawnLayers;
import weft.spawn.SpawnLoop;
import weft.spawn.SpawnReach;
import weft.spawn.SpawnStarts;
import weft.spawn.SpawnTables;
import weft.state.Shared;

/**
 * The chunk loop of a level, without a look at the chunks in which nothing happens.
 *
 * <p>In a tick Paper visits thousands of chunks: it asks whether a player is near, adds to the inhabited time, starts a spawn attempt
 * for each category that is not full, and rolls dice for the random ticks. Nearly all of that comes to nothing. Here a chunk is one
 * row in a few arrays, with two numbers: the risk that a random tick happens in it, and the risk that a spawn attempt gets past
 * its start position (see {@link Hazard}). The loop subtracts them from what is left until the next success, and only a chunk in
 * which something happens is touched.</p>
 *
 * <p>The rows have the order in which the chunks came into {@code ServerLevel.moonrise$getPlayerTickingChunks()} and move with it, so
 * chunks get their turn in the same order as in Paper's loop, unless a plugin sorts that list itself. {@link TickPlan} draws the
 * random ticks of all rows before the loop starts. A row is changed when something changes that it was made from: a player's position, the full
 * categories around him, blocks. {@link #UNKNOWN} as a risk is never survived, so the chunk is looked at when it is its turn.</p>
 *
 * <p>Which chunks tick is decided in {@link #begin}. Until {@link #end} no row moves, whatever plugins do meanwhile, as Paper works
 * on a copy of its list.</p>
 *
 * <p>Any tick thread may report changes. What is written into the rows and pages is written with the lock of the level's tables, because a player
 * is near chunks of several areas, and rows do not move while more than one thread ticks, see {@link #catchUp}. So a row can be read without the
 * lock by whoever its chunk belongs to. The loop itself, {@link #run} with its fields, is only for one thread at a time.</p>
 *
 * <p><b>One per area.</b> While the land of a level is divided ({@link weft.area.AreaMap}), each area has a table with its own chunks and its own players, and
 * nobody else touches it: then all loops can run at the same time. That is enough, because what a player loads around himself is larger than the squares here, so
 * no chunk of another area is in them. While it is still loading there could be one: then {@link weft.area.AreaMap} joins the two areas. {@link #move} hands
 * a row over with what is known about the chunk.</p>
 */
public final class TickTable {

    public static final Switch SWITCH = Switch.of("ticktable", true);

    /** In a tick, whether the table can do what Paper's loop does. The random ticks and the spawning are Weft's then, never Paper's. */
    public static boolean isUsable(final ServerLevel level) {
        return SWITCH.on() && RandomTicks.HAZARD.on() && SpawnLoop.CAPS.on() && SpawnLoop.START.on() && SpawnReach.SWITCH.on()
            && level.paperConfig().entities.spawning.perPlayerMobSpawns;
    }

    public static final double UNKNOWN = Double.POSITIVE_INFINITY;
    private static final double BLOCK_TICK_RANGE = 16384.0; // the one that ServerChunkCache.isChunkNearPlayer uses

    private static final int LENGTH = 16; // of the arrays without a row, some servers have many levels
    private static final int CHECKED = 256; // a round of the checks for unreported changes takes that many ticks
    private static final int LIVE_CHECKED = 32; // rounds, against changes behind the back of the sections
    private static final int STARTS_CHECKED = 2; // chunks per tick, for the same reason

    // Bits of a row. Near means that a player is close enough, for block ticks or for spawning.
    private static final byte TICKS = 1;
    private static final byte SPAWNS = 2;

    private static final Hazard NO_STARTS = Hazard.never();

    private final ServerLevel level;
    private final RandomTicks randomTicks;
    private final int sections; // of a chunk
    private final boolean ofArea;
    @Nullable
    private final weft.area.Area area;
    private final Object lock;

    // the rows
    private int size;
    private LevelChunk[] chunks = new LevelChunk[LENGTH];
    private int[] chunkX = new int[LENGTH];
    private int[] chunkZ = new int[LENGTH];
    private byte[] near = new byte[LENGTH];
    private int[] full = new int[LENGTH]; // a bit per mob category that is full for a player around, all bits if there is no player
    private int[] reach = new int[LENGTH]; // SpawnReach.around
    private double[] blockRisk = new double[LENGTH]; // of one roll for each section
    private long[] tickingSections = new long[LENGTH]; // LevelChunk.weft$randomTickSections, only if blockRisk is known
    private short[] tickingBlocks; // per section, only valid for the ticking sections
    private double[] starts = new double[LENGTH * SpawnStarts.NUMBERS]; // see SpawnStarts, all UNKNOWN if they are not known
    private double[] layerRisk = new double[LENGTH * SpawnLayers.CATEGORIES]; // the same for SpawnLayers
    private double[] tickRisk = new double[LENGTH]; // what the loop subtracts
    private double[] startRisk = new double[LENGTH];
    private boolean[] stale = new boolean[LENGTH]; // the live blocks of the chunk have to be found, see LiveTicks

    private final Long2ReferenceOpenHashMap<Page> pages = new Long2ReferenceOpenHashMap<>();
    private Page lastPage;
    private long lastKey;
    private boolean reachUnknown; // for some row
    private int tablesVersion; // of the SpawnTables

    // What the risks were made with. Everything is made again when one of these changes.
    private int speed;
    private int usedSpeed;
    private double thunder;
    private double ice; // where it can freeze
    private double iceEverywhere;
    private int wanted;
    private final int[] startIndex = new int[MobCategory.values().length]; // per category, the number of starts that counts for it
    private int layered; // the categories for which only some layers count, see SpawnLayers
    private boolean allStarts; // every chunk is visited, because Paper's code decides

    // during the loop
    private boolean running;
    private int row = -1;
    private long passing;
    private int epoch;
    private boolean reachKnown; // somebody looks after changes of the biomes
    private final List<Runnable> afterwards = new ArrayList<>(); // with the lock
    private boolean takingIn;
    private boolean moving; // the next chunk comes from another table

    private long inhabited; // the sum of the ticks of all loops
    private int nextCheck;
    private volatile boolean changedElsewhere; // some chunk was changed by another thread

    // for LiveTicks
    private boolean used; // in the last tick
    private boolean checked; // checkSome has run for the next tick
    private boolean live; // the side of the switch the chunks were counted for
    private int liveGeneration;
    private int nextStale;
    private int nextSearch; // the tick, if there was nothing to do
    private boolean searched; // since the last loop
    // null for the whole level
    @Nullable private final SlowRound checks;
    @Nullable private final SlowRound startChecks;
    @Nullable private final SlowRound searches;
    private int round; // of the checks
    private int startRound; // counts ticks. Only the first chunks of each tick get a look at their starts, so which ticks look at all chunks follows no pattern
    private final LongOpenHashSet forgottenElsewhere = new LongOpenHashSet(); // chunks around which another thread changed something, guarded by itself

    private final LiveTicks liveTicks = new LiveTicks(); // the buffers of the search
    private final TickPlan plan;
    private boolean planned; // the plan wants to know what changes
    @Nullable
    private ChunkPreview preview; // made at the first use, when the engine has its threads
    private boolean previewed; // the preview does the turns, and wants to know what changes

    private final TickTableCheck verifier; // only in the verify mode
    @Nullable private Predicate<LevelChunk> paper; // the same

    // only for an area
    @Nullable private LoopAhead ahead;
    private boolean lent; // to another thread, see LoopAhead
    private List<Runnable> waiting = new ArrayList<>(0); // until it is back

    /** Like PlayerSquares, with what the table has marked for the player. */
    @FunctionalInterface
    public interface AroundVisitor {
        void accept(ServerPlayer player, Around around, int nearX, int nearZ, int nearRadius, int countX, int countZ, int countRadius);
    }

    /** What the players mean for the 32x32 chunks of a region. The numbers are counts of players. */
    private static final class Page {
        final int[] row = new int[1024]; // + 1
        final short[] ticks = new short[1024];
        final short[] spawns = new short[1024];
        final short[] counts = new short[1024]; // players who count the mobs here
        // 16 bits per mob category: players for whom it is full
        final long[] fullLow = new long[1024];
        final long[] fullHigh = new long[1024];
        int uses;
    }

    /** What one player has marked. Belongs to the player's entry in {@link NearbyPlayers}, so it lives as long as he is in the level. */
    public static final class Around {
        /** Where the marks are. */
        @Nullable
        TickTable table;
        final Disc ticks = new Disc();
        final Disc spawns = new Disc();
        int chunkX, chunkZ;
        int radius = -1;
        int full;

        /** The player leaves the level, or goes to another area. */
        public void leave() {
            if (this.table != null) {
                this.table.remove(this);
            }
        }

        @Nullable
        public TickTable table() {
            return this.table;
        }
    }

    /** The players that count here, with their squares. */
    @FunctionalInterface
    public interface Players {
        void forEach(AroundVisitor visitor);
    }

    /** The chunks of a square whose middle is closer to a point than some range: an interval in each row. */
    private static final class Disc {
        int chunkX, chunkZ;
        int radius = -1;
        double x, z, range;
        int[] from = new int[0];
        int[] to = new int[0]; // inclusive, smaller than from if there is none
        /** How far the point has moved in all since these numbers began. */
        double way;
        /** By row: as long as {@link #way} is less, no chunk of the row can have come into the range or left it. */
        double[] until = {};
        /** The least of them. */
        double least;

        void forgetWay() {
            this.way = 0.0;
            this.least = -1.0;
            Arrays.fill(this.until, -1.0);
        }
    }

    /** Who walks looks only at the rows of chunks of which one can have come into his range or left it since he was there last, not at all of them in each tick. */
    private static final weft.Switch STEPS = weft.Switch.of("ticktable.steps", true);
    /** More than all errors of the numbers. */
    private static final double INEXACT = 1.0E-5;
    /** After so many blocks the way begins again, so that its errors do not add up. */
    private static final double LONGEST_WAY = 1000.0;

    /** For the whole level. */
    public TickTable(final ServerLevel level, final RandomTicks randomTicks) {
        this(level, randomTicks, null);
    }

    /** @param area whose it is, or null: only the thread that runs an area comes to its table, and the server thread while the area is at rest. All others leave something for it */
    public TickTable(final ServerLevel level, final RandomTicks randomTicks, @Nullable final weft.area.Area area) {
        final boolean ofArea = area != null;
        this.area = area;
        this.ofArea = ofArea;
        this.lock = ofArea ? new Object() : null;
        this.checks = ofArea ? new SlowRound() : null;
        this.startChecks = ofArea ? new SlowRound() : null;
        this.searches = ofArea ? new SlowRound() : null;
        this.level = level;
        this.randomTicks = randomTicks;
        this.sections = level.getSectionsCount();
        this.tickingBlocks = new short[LENGTH * this.sections];
        this.plan = new TickPlan(this, randomTicks);
        this.verifier = Weft.VERIFY && !ofArea ? new TickTableCheck(this, level, randomTicks) : null;
        if (ofArea) { // its chunks come from another table with what is known about them, see move
            this.live = LiveTicks.SWITCH.on();
            this.liveGeneration = StateFacts.stateGeneration();
        }
    }

    public boolean isOfArea() {
        return this.ofArea;
    }

    /** The table that has or would have a row for this chunk. Null if there are no tables. */
    @Nullable
    public static TickTable of(final LevelChunk chunk) {
        final TickTable table = chunk.weft$table;
        return table != null ? table : chunk.weft$area != null ? chunk.weft$area.current().table() : chunk.level.weft$tickTable;
    }

    /** {@link #inhabited} for any thread. */
    public static long inhabitedIn(@Nullable final TickTable table, final LevelChunk chunk) {
        return table == null ? 0L : table.inhabited(chunk);
    }

    // ---- one tick

    /**
     * At the place where Paper makes the list of the chunks to tick. Call {@link #end} in any case.
     *
     * @param paper whether Paper would tick the chunk, only asked in the verify mode
     */
    public void begin(@Nullable final Players players, final Predicate<LevelChunk> paper) {
        this.takeIn(); // also what the chunk system has done since the front: whoever gets here runs the loop of the whole level
        this.paper = paper;
        if (players != null) { // else they have their marks already, see mark
            players.forEach((player, around, nearX, nearZ, nearRadius, countX, countZ, countRadius) -> { // with the lock of the level if it is for the level
                this.claim(around);
                this.update(around.ticks, true, player, player.isSpectator() ? 0.0 : BLOCK_TICK_RANGE, nearX, nearZ, nearRadius);
            });
        }
        this.running = true;
        if (!this.ofArea && ChunkPreview.isUsable(this.level, this)) {
            Crew.hold(); // they are awake when the loop starts
        }
        if (this.verifier != null) {
            this.verifier.checkRows(paper);
        }
    }

    public void end() {
        this.running = false;
        this.planned = false;
        if (!this.ofArea && ChunkPreview.FEATURE.enabled()) { // also if there was an exception, or if begin was called and run was not
            this.previewed = false;
            if (this.preview != null) {
                this.preview.close();
            }
            Crew.release();
        }
        this.row = -1;
        this.passing = 0L;
        this.catchUp();
    }

    /**
     * Gives a row to the chunks that came and takes away those of the chunks that left since {@link #begin}, or while several threads ticked: a row
     * never moves while others may write their own. To be called at the front of the tick when nothing else runs. {@link #begin} does it too.
     */
    public void catchUp() {
        if (this.ofArea || !Shared.isShared()) {
            this.takeIn();
        }
    }

    private void takeIn() {
        if (this.afterwards.isEmpty() && (this.ofArea || !Shared.isShared())) {
            return;
        }
        synchronized (this.lock()) {
            this.takingIn = true;
            try {
                this.afterwards.forEach(Runnable::run);
            } finally {
                this.takingIn = false;
                this.afterwards.clear();
            }
        }
    }

    /** Nobody waits for a row. Whoever runs the area. */
    public boolean isUpToDate() {
        return this.afterwards.isEmpty();
    }

    /** Whether the rows have to stay where they are. With the lock. */
    private boolean isFixed() {
        return (this.running || this.lent || !this.ofArea && Shared.isShared()) && !this.takingIn;
    }

    /**
     * Whether another thread may be at this table: the squares of a player reach chunks of other areas, beyond land that is not loaded. Then the chunk comes or goes when that thread
     * begins its next loop, or at the end of the tick. The same while something like that still waits, so that all of it happens in order. With the lock.
     */
    private boolean isElsewhere() {
        return this.ofArea && !this.takingIn && (!this.afterwards.isEmpty() || !weft.area.Here.holds(this.area));
    }

    private Object lock() {
        return this.ofArea ? this.lock : this.level.moonrise$getEntityLookup();
    }

    /** Everything that Paper's chunk loop does in one tick. {@code spawning} is null if there is nothing to spawn. */
    public void run(@Nullable final SpawnLoop spawning, final long inhabited, final int speed) {
        this.used = true;
        this.readChangesFromElsewhere();
        if (!this.checked) {
            this.checkSome();
        }
        this.checked = false;
        this.updateLive();
        this.speed = Math.max(speed, 0); // the game rule can be negative
        this.reachKnown = spawning != null && spawning.looksAfterReach();
        this.readWeather();
        if (spawning == null) {
            this.setSpawning(0, this.startIndex, 0, false);
        }
        this.passing = inhabited;
        if (Weft.VERIFY && this.ofArea) {
            this.verifyMarks(spawning);
        }
        int from = 0;
        if (!this.ofArea && ChunkPreview.isUsable(this.level, this)) {
            if (this.preview == null) {
                this.preview = new ChunkPreview(this.level, this, this.randomTicks);
            }
            this.previewed = true;
            from = this.preview.visit(spawning);
            this.previewed = false;
            Crew.release();
        } else if (TickPlan.SWITCH.on() && this.sections <= Long.SIZE) {
            final long x15d = Timings.start(); this.plan.draw(); Timings.end(Timings.Phase.X_DRAW, x15d);
            this.planned = true;
            from = this.visitPlanned(spawning);
            this.planned = false;
        }
        this.visit(spawning, from);
        this.inhabited += inhabited;
        this.row = -1;
    }

    /** Asks for some rows of an area what Paper would ask for the chunk, with a look at the players around. */
    private void verifyMarks(@Nullable final SpawnLoop spawning) {
        for (int i = Math.min(32, this.size); i > 0; --i) {
            final int row = java.util.concurrent.ThreadLocalRandom.current().nextInt(this.size);
            final LevelChunk chunk = this.chunks[row];
            final boolean ticks = this.paper.test(chunk);
            if (ticks && !this.ticks(row) && !this.level.weft$areas.isNearSomebodyOnLand(chunk.locX, chunk.locZ)) {
                Verify.check("marks.withoutland", true, () -> ""); // known, see AreaMap.joinAroundPlayers. Only counted
                continue;
            }
            Verify.check("marks.near", this.ticks(row) == ticks, () -> chunk.getPos() + " ticks: " + ticks);
            if (spawning != null) {
                Verify.check("marks.spawns", this.mayStart(row) == (ticks && this.level.getChunkSource().chunkMap.anyPlayerCloseEnoughForSpawning(chunk.getPos(), true)), () -> chunk.getPos().toString());
                if (this.mayStart(row)) {
                    spawning.verify(chunk, this.openAnywhere(row), this.open(row));
                }
            }
        }
    }

    /** A tick in which Paper's loop visits the chunks. Nobody looks after changes from other threads then, so the live blocks are forgotten. */
    public void leaveOut() {
        if (this.used) {
            this.used = false;
            if (this.verifier != null) {
                this.verifier.leaveOut();
            }
            this.forgetLive();
        }
    }

    /** The rows from {@code first} on. The random ticks are drawn when it is their turn. */
    private void visit(@Nullable final SpawnLoop spawning, final int first) {
        final Hazard ticks = this.randomTicks.hazard();
        final Hazard starts = spawning == null ? NO_STARTS : spawning.hazard();
        for (int row = first; row < this.size; ++row) {
            final int from = row;
            row = Hazard.passAll(ticks, this.tickRisk, starts, this.startRisk, from, this.size);
            this.arrive(from, row, spawning);
            if (row == this.size) {
                break;
            }
            this.between();
            final LevelChunk chunk = this.chunks[row];
            this.spawn(row, chunk, spawning, starts);
            this.countIfUnknown(row);
            if (!ticks.passes(this.tickRisk[row])) {
                this.randomTicks.walk(chunk, this.speed, this.thunder, this.iceRisk(row), 0);
            }
            // a listener may have changed anything
            if (this.epoch != MainEpoch.now()) {
                this.readWeather();
            }
            if (spawning != null) {
                spawning.refreshIfNeeded();
            }
        }
    }

    /**
     * The same with random ticks that are drawn already.
     *
     * @return the first row that is not done, because the chances of all rows have changed, or the size
     */
    private int visitPlanned(@Nullable final SpawnLoop spawning) {
        final Hazard starts = spawning == null ? NO_STARTS : spawning.hazard();
        for (int row = 0; row < this.size; ++row) {
            final int from = row;
            row = starts.passAll(this.startRisk, from, this.plan.nextAfter(from - 1, this.size));
            this.arrive(from, row, spawning);
            if (row == this.size) {
                break;
            }
            this.between();
            final LevelChunk chunk = this.chunks[row];
            this.spawn(row, chunk, spawning, starts);
            this.plan.tick(row, chunk);
            if (this.epoch != MainEpoch.now() && this.readWeather()) {
                this.arrive(row + 1, row, spawning);
                return row + 1;
            }
            if (spawning != null) {
                spawning.refreshIfNeeded();
            }
        }
        return this.size;
    }

    /** The main thread can do something in this area before the next chunk. */
    private void between() {
        if (this.ofArea) {
            Lane.between(Here.now());
        }
    }

    /** The rows from .. to - 1 are done without a look at their chunks, now it is the turn of {@code to}. They have their inhabited time then. */
    void arrive(final int from, final int to, @Nullable final SpawnLoop spawning) {
        if (this.verifier != null) {
            this.verifier.checkQuiet(from, to, spawning);
        }
        this.row = to;
        if (this.verifier != null) {
            this.verifier.checkInhabited(from, to, this.passing);
        }
    }

    /**
     * After a turn: a listener may have changed anything.
     *
     * @return whether the risks of all rows were made again
     */
    boolean learnChanges(@Nullable final SpawnLoop spawning) {
        if (this.epoch == MainEpoch.now()) {
            return false;
        }
        final boolean all = this.readWeather();
        if (spawning != null) {
            spawning.refreshIfNeeded();
        }
        return all;
    }

    private void spawn(final int row, final LevelChunk chunk, @Nullable final SpawnLoop spawning, final Hazard starts) {
        if (!starts.passes(this.startRisk[row])) {
            final long time = Timings.startDetail();
            spawning.spawn(this, row, chunk);
            Timings.endDetail(Timings.Phase.SPAWN, time);
        }
    }

    boolean isCounted(final int row) {
        return this.blockRisk[row] != UNKNOWN;
    }

    /** True if the risk of the row was not known before. */
    boolean countIfUnknown(final int row) {
        if (this.blockRisk[row] != UNKNOWN) {
            return false;
        }
        this.chunks[row].weft$countRandomTicks(); // it reports to blocksCounted
        return true;
    }

    /** A copy of the chunks that are close enough to a player for block ticks. */
    public List<LevelChunk> tickingChunks() {
        final List<LevelChunk> ticking = new ArrayList<>();
        for (int row = 0; row < this.size; ++row) {
            if ((this.near[row] & TICKS) != 0) {
                ticking.add(this.chunks[row]);
            }
        }
        return ticking;
    }

    /** Only the spawning, for the test that compares it with Paper's. */
    public void visitSpawns(final SpawnLoop spawning, final Consumer<LevelChunk> afterVisit) {
        for (int row = 0; row < this.size; ++row) {
            if (!spawning.hazard().passes(this.startRisk[row])) {
                spawning.spawn(this, row, this.chunks[row]);
                spawning.refreshIfNeeded();
                afterVisit.accept(this.chunks[row]);
            }
        }
    }

    /** Whether the risks of all rows were made again. */
    private boolean readWeather() {
        synchronized (this.lock()) {
            this.epoch = MainEpoch.now();
            final boolean rain = this.level.isRaining();
            final boolean iceAndSnow = this.speed > 0 && !this.level.paperConfig().environment.disableIceAndSnow;
            final int thunderChance = this.level.spigotConfig.thunderChance;
            final double thunder = rain && !this.level.paperConfig().environment.disableThunder && this.level.isThundering() && thunderChance > 0 ? Hazard.of(1.0 / thunderChance) : 0.0;
            final double ice = iceAndSnow ? RandomTicks.ICE : 0.0;
            final double iceEverywhere = rain || !this.reachKnown ? ice : 0.0;
            if (this.thunder == thunder && this.ice == ice && this.iceEverywhere == iceEverywhere && this.speed == this.usedSpeed) {
                return false;
            }
            this.thunder = thunder;
            this.ice = ice;
            this.iceEverywhere = iceEverywhere;
            this.usedSpeed = this.speed;
            for (int row = 0; row < this.size; ++row) {
                this.refreshTickRisk(row);
            }
            return true;
        }
    }

    /** The risk of one roll for ice and snow. Without rain only water in a cold biome can change. */
    double iceRisk(final int row) {
        return (this.reach[row] & SpawnTables.FREEZES) != 0 ? this.ice : this.iceEverywhere;
    }

    /** Any thread, after LevelChunk.weft$changedElsewhere of some chunk was set. */
    public void changedElsewhere() {
        this.changedElsewhere = true;
    }

    /** Plugins write blocks on other threads, which cannot touch the rows. */
    private void readChangesFromElsewhere() {
        if (!this.changedElsewhere) {
            return;
        }
        this.changedElsewhere = false; // before the look at the chunks, so that a later change is found in the next tick
        final long[] forgotten;
        synchronized (this.forgottenElsewhere) {
            forgotten = this.forgottenElsewhere.toLongArray();
            this.forgottenElsewhere.clear();
        }
        for (final long chunk : forgotten) {
            this.forgetLiveAround(CoordinateUtils.getChunkX(chunk), CoordinateUtils.getChunkZ(chunk));
        }
        for (int row = 0; row < this.size; ++row) {
            final LevelChunk chunk = this.chunks[row];
            if (chunk.weft$changedElsewhere) {
                chunk.weft$changedElsewhere = false;
                this.blocksChanged(chunk);
                chunk.weft$startsChanged();
            }
        }
    }

    /** Does the look of the next tick at some chunks now, see {@link Pause}. */
    void checkAhead() {
        if (!this.checked && this.size != 0) {
            this.checkSome();
            this.checked = true;
        }
    }

    /** Sections report their changes. Only a plugin that replaces a section of a loaded chunk gets past that. */
    private void checkSome() {
        final int count = this.checks == null ? Math.min(this.size, this.size / CHECKED + 1) : this.checks.take(this.level, this.level.weft$areas.rows() / CHECKED + 1, this.size);
        final int starts = this.startChecks == null ? Math.min(STARTS_CHECKED, count) : this.startChecks.take(this.level, STARTS_CHECKED, this.size);
        ++this.startRound;
        for (int i = 0; i < Math.max(count, starts); ++i) {
            this.nextCheck = this.nextCheck + 1 < this.size ? this.nextCheck + 1 : 0;
            final LevelChunk chunk = this.chunks[this.nextCheck];
            if (this.verifier != null && this.live == LiveTicks.SWITCH.on()) { // else updateLive() is about to count all rows anew
                this.verifier.checkReports(chunk);
            }
            this.round += this.nextCheck == 0 ? 1 : 0;
            if (Touched.forTicks(chunk) | Touched.all(this.round, this.nextCheck)) {
                chunk.weft$countRandomTicks();
            }
            if (this.round % LIVE_CHECKED == 0) {
                this.stale[this.nextCheck] |= Touched.forLive(chunk) | Touched.all(this.round / LIVE_CHECKED, this.nextCheck);
            }
            if (i < starts && chunk.weft$starts != null && (Touched.forStarts(chunk) | Touched.all(this.startRound * 0x9E3779B9 >>> 29, 0))) {
                chunk.weft$startsChanged();
            }
        }
    }

    // ---- the live blocks, see LiveTicks

    private void updateLive() {
        if (!LiveTicks.SWITCH.enabled()) {
            return;
        }
        if (this.liveGeneration != StateFacts.stateGeneration()) {
            this.liveGeneration = StateFacts.stateGeneration();
            this.forgetLive();
        }
        if (this.live != LiveTicks.SWITCH.on()) {
            this.live = LiveTicks.SWITCH.on();
            for (int row = 0; row < this.size; ++row) {
                this.chunks[row].weft$countRandomTicks();
            }
        }
        if (!this.searched && (this.searches == null || this.searches.take(this.level, 1, this.size) != 0)) { // there was no pause
            this.findLive();
        }
        this.searched = false;
    }

    /** Finds the live blocks of the next chunk that needs it. False if there is none for now. */
    public boolean findLive() {
        this.searched = true;
        if (!this.used || MinecraftServer.currentTick < this.nextSearch) {
            return false;
        }
        for (int i = 0; i < this.size; ++i) {
            this.nextStale = this.nextStale + 1 < this.size ? this.nextStale + 1 : 0;
            final LevelChunk chunk = this.chunks[this.nextStale];
            if (this.stale[this.nextStale] && (this.near[this.nextStale] & TICKS) != 0 && LiveTicks.isQuiet(chunk)) {
                this.stale[this.nextStale] = false;
                this.liveTicks.find(this.level, chunk);
                chunk.weft$countRandomTicks();
                return true;
            }
        }
        this.nextSearch = MinecraftServer.currentTick + 20;
        return false;
    }

    /** The live blocks of a chunk are others now. */
    void liveChanged(final LevelChunk chunk) {
        chunk.weft$liveChanged = MinecraftServer.currentTick;
        final TickTable table = chunk.weft$table; // between two ticks a neighbour can belong to an area that joins this one at the next front
        if (table != null && chunk.weft$row >= 0) {
            table.stale[chunk.weft$row] = true;
        }
        chunk.weft$tickingBlocksChanged();
    }

    private void forgetLive() {
        for (int row = 0; row < this.size; ++row) {
            LiveTicks.forget(this.chunks[row]);
            this.liveChanged(this.chunks[row]);
        }
    }

    void forgetLiveAround(final int chunkX, final int chunkZ) {
        for (int z = chunkZ - 1; z <= chunkZ + 1; ++z) {
            for (int x = chunkX - 1; x <= chunkX + 1; ++x) {
                final LevelChunk chunk = this.level.weft$chunk(x, z);
                if (chunk != null) {
                    LiveTicks.forget(chunk);
                    this.liveChanged(chunk);
                }
            }
        }
    }

    /** The same from any thread. */
    void forgetLiveElsewhere(final int chunkX, final int chunkZ) {
        synchronized (this.forgottenElsewhere) {
            this.forgottenElsewhere.add(CoordinateUtils.getChunkKey(chunkX, chunkZ));
        }
        this.changedElsewhere = true;
    }

    // ---- spawning

    /**
     * What the risks of the starts are made of.
     *
     * @param wanted     the categories that are to be spawned, a bit per category
     * @param startIndex which number of {@link SpawnStarts} counts for each category
     * @param layered    a bit per category that has {@link SpawnLayers} which count now
     * @param all        visit every chunk
     */
    public void setSpawning(final int wanted, final int[] startIndex, final int layered, final boolean all) {
        synchronized (this.lock()) {
            if (this.wanted == wanted && this.layered == layered && this.allStarts == all && Arrays.equals(this.startIndex, startIndex)) {
                return;
            }
            this.wanted = wanted;
            this.layered = layered;
            this.allStarts = all;
            System.arraycopy(startIndex, 0, this.startIndex, 0, startIndex.length);
            for (int row = 0; row < this.size; ++row) {
                this.refreshStartRisk(row);
            }
        }
    }

    /** The spawn tables were made again, or this table is that of a new area: then its chunks may know their starts and their reach already. */
    public void forgetSpawns(final int tablesVersion) {
        synchronized (this.lock()) {
            this.tablesVersion = tablesVersion;
            for (int row = 0; row < this.size; ++row) {
                this.reach[row] = SpawnReach.UNKNOWN;
                this.setStarts(row, this.startsOf(row));
                this.refresh(row);
            }
            this.reachUnknown = true;
        }
    }

    /** Asks for the reach of the chunks where it is not known. Once per tick. */
    public void learnReach(final SpawnReach spawnReach) {
        if (!this.reachUnknown) {
            return;
        }
        this.reachUnknown = false;
        for (int row = 0; row < this.size; ++row) {
            if (this.reach[row] == SpawnReach.UNKNOWN) {
                if (!spawnReach.mayLook()) {
                    this.reachUnknown = true;
                    return;
                }
                this.reach[row] = spawnReach.around(this.chunks[row]);
                this.reachUnknown |= this.reach[row] == SpawnReach.UNKNOWN;
                synchronized (this.lock()) {
                    this.refreshLayers(row, this.startsOf(row));
                    this.refresh(row);
                }
            }
        }
    }

    /** Whether a player is close enough for spawning. */
    public boolean mayStart(final int row) {
        return this.near[row] == (TICKS | SPAWNS);
    }

    /** Null if they are not known for these spawn tables. */
    @Nullable
    private SpawnStarts startsOf(final int row) {
        final SpawnStarts starts = this.chunks[row].weft$starts;
        return starts != null && starts.version() == this.tablesVersion ? starts : null;
    }

    /** The next row from this one on whose start positions have to be counted before anything can spawn there, or -1. */
    public int nextUncounted(final int from, final int tablesVersion) {
        for (int row = this.allStarts || tablesVersion != this.tablesVersion ? this.size : from; row < this.size; ++row) {
            if (this.startRisk[row] == UNKNOWN && this.startsOf(row) == null) {
                return row;
            }
        }
        return -1;
    }

    /** The risk that an attempt gets past its start position. Only for an open category. */
    public double startRisk(final int row, final int category) {
        return this.isLayered(category) ? this.layerRisk[row * SpawnLayers.CATEGORIES + SpawnLayers.indexOf(category)]
            : this.starts[row * SpawnStarts.NUMBERS + this.startIndex[category]];
    }

    private boolean isLayered(final int category) {
        return (this.layered >> category & 1) != 0;
    }

    /** What {@link #startRisk} was made with, or null if all layers count. */
    @Nullable
    public SpawnLayers layers(final int row, final int category) {
        return this.isLayered(category) ? this.layersOf(row) : null;
    }

    SpawnLayers layersOf(final int row) {
        return SpawnReach.layers(this.reach[row], this.chunks[row]);
    }

    public boolean areStartsKnown(final int row) {
        return this.starts[row * SpawnStarts.NUMBERS] != UNKNOWN;
    }

    /** {@code LevelChunk.weft$starts} was written. */
    public void startsChanged(final LevelChunk chunk) {
        if (this.lent && Crew.isOwner()) {
            this.waiting.add(() -> this.startsChanged(chunk));
            return;
        }
        synchronized (this.lock()) {
            this.setStarts(chunk.weft$row, chunk.weft$starts);
            this.refreshStartRisk(chunk.weft$row);
            if (this.previewed) {
                this.preview.startsChanged(chunk.weft$row);
            }
        }
    }

    /** The wanted categories that are full for no player who counts the mobs of this chunk and that have mobs around it. 0 if no player is close enough. */
    public int open(final int row) {
        return this.mayStart(row) ? this.wanted & ~this.full[row] & this.reach[row] : 0;
    }

    // ---- for the plans and the verify mode

    public int size() {
        return this.size;
    }

    public LevelChunk chunk(final int row) {
        return this.chunks[row];
    }

    public int chunkX(final int row) {
        return this.chunkX[row];
    }

    public int chunkZ(final int row) {
        return this.chunkZ[row];
    }

    /** The first of the rows from..end - 1 where an attempt gets past its start, or {@code end}. The hazard has not passed it yet. */
    public int nextStart(final Hazard hazard, final int from, final int end) {
        return hazard.passAll(this.startRisk, from, end);
    }

    /** The risk of all open categories together. */
    public double startRisk(final int row) {
        return this.startRisk[row];
    }

    int speed() {
        return this.speed;
    }

    double thunder() {
        return this.thunder;
    }

    double[] tickRisks() {
        return this.tickRisk;
    }

    /** A bit per section with ticking blocks. */
    long tickingSections(final int row) {
        return this.tickingSections[row];
    }

    int tickingBlocks(final int row, final int section) {
        return this.tickingBlocks[row * this.sections + section];
    }

    boolean ticks(final int row) {
        return (this.near[row] & TICKS) != 0;
    }

    double tickRisk(final int row) {
        return this.tickRisk[row];
    }

    /** {@link #open} without the reach. */
    int openAnywhere(final int row) {
        return this.wanted & ~this.full[row];
    }

    // ---- the chunks

    /** The chunk was added at the end of the list. */
    public void add(final LevelChunk chunk) {
        synchronized (this.lock()) {
            if (this.isFixed() || this.isElsewhere()) {
                if (this.ofArea) {
                    this.level.weft$areas.tablesWait = true;
                }
                this.afterwards.add(() -> this.add(chunk));
                return;
            }
            final int row = this.size++;
            if (row == this.chunks.length) {
                this.resize(2 * row);
            }
            chunk.weft$table = this;
            chunk.weft$row = row;
            this.chunks[row] = chunk;
            this.chunkX[row] = chunk.locX;
            this.chunkZ[row] = chunk.locZ;
            this.near[row] = 0;
            this.reach[row] = SpawnReach.UNKNOWN;
            this.blockRisk[row] = UNKNOWN;
            this.stale[row] = true;
            if (!this.moving) {
                LiveTicks.forget(chunk); // the chunks around may be others than before
            }
            this.setStarts(row, this.startsOf(row));
            this.reachUnknown = true;
            if (chunk.weft$changedElsewhere) { // while it was not in the table
                this.changedElsewhere = true;
            }
            final Page page = this.page(chunk.locX, chunk.locZ);
            final int cell = cell(chunk.locX, chunk.locZ);
            page.row[cell] = row + 1;
            ++page.uses;
            this.refresh(page, cell);
        }
    }

    /** The chunk was removed from the list, and the last one took its place. */
    public void remove(final LevelChunk chunk) {
        synchronized (this.lock()) {
            if (this.isFixed() || this.isElsewhere()) {
                if (this.ofArea) {
                    this.level.weft$areas.tablesWait = true;
                }
                this.afterwards.add(() -> this.remove(chunk));
                return;
            }
            if (chunk.weft$table != this) {
                return;
            }
            final int row = chunk.weft$row;
            if ((this.near[row] & TICKS) != 0) {
                this.settle(chunk);
            }
            chunk.weft$row = -1;
            chunk.weft$table = null;
            final Page page = this.page(chunk.locX, chunk.locZ);
            page.row[cell(chunk.locX, chunk.locZ)] = 0;
            this.release(page, chunk.locX, chunk.locZ);

            final int last = --this.size;
            if (row != last) {
                final LevelChunk moved = this.chunks[last];
                moved.weft$row = row;
                this.page(moved.locX, moved.locZ).row[cell(moved.locX, moved.locZ)] = row + 1;
                this.chunks[row] = moved;
                this.chunkX[row] = moved.locX;
                this.chunkZ[row] = moved.locZ;
                this.near[row] = this.near[last];
                this.full[row] = this.full[last];
                this.reach[row] = this.reach[last];
                this.blockRisk[row] = this.blockRisk[last];
                this.stale[row] = this.stale[last];
                this.tickingSections[row] = this.tickingSections[last];
                System.arraycopy(this.tickingBlocks, last * this.sections, this.tickingBlocks, row * this.sections, this.sections);
                System.arraycopy(this.starts, last * SpawnStarts.NUMBERS, this.starts, row * SpawnStarts.NUMBERS, SpawnStarts.NUMBERS);
                System.arraycopy(this.layerRisk, last * SpawnLayers.CATEGORIES, this.layerRisk, row * SpawnLayers.CATEGORIES, SpawnLayers.CATEGORIES);
                this.tickRisk[row] = this.tickRisk[last];
                this.startRisk[row] = this.startRisk[last];
            }
            this.chunks[last] = null;
            if (last == 0) {
                this.resize(LENGTH);
            }
        }
    }

    /** Gives the row of a chunk to another table, which has its land from now on. Server thread, while no loop runs. */
    public static void move(final LevelChunk chunk, final TickTable to) {
        final TickTable from = chunk.weft$table;
        if (from == null || from == to) {
            return;
        }
        final int row = chunk.weft$row;
        final boolean counted = from.blockRisk[row] != UNKNOWN;
        final boolean stale = from.stale[row];
        final boolean sameLive = from.live == to.live && from.liveGeneration == to.liveGeneration;
        from.remove(chunk);
        to.moving = true;
        to.add(chunk);
        to.moving = false;
        if (chunk.weft$table == to) { // not put off
            to.stale[chunk.weft$row] = stale;
            if (counted && sameLive) {
                to.blocksCounted(chunk);
            }
        }
        if (!sameLive) { // the other table was about to forget them
            LiveTicks.forget(chunk);
            to.liveChanged(chunk);
        }
    }

    private void resize(final int length) {
        this.chunks = Arrays.copyOf(this.chunks, length);
        this.chunkX = Arrays.copyOf(this.chunkX, length);
        this.chunkZ = Arrays.copyOf(this.chunkZ, length);
        this.near = Arrays.copyOf(this.near, length);
        this.full = Arrays.copyOf(this.full, length);
        this.reach = Arrays.copyOf(this.reach, length);
        this.blockRisk = Arrays.copyOf(this.blockRisk, length);
        this.stale = Arrays.copyOf(this.stale, length);
        this.tickingSections = Arrays.copyOf(this.tickingSections, length);
        this.tickingBlocks = Arrays.copyOf(this.tickingBlocks, length * this.sections);
        this.starts = Arrays.copyOf(this.starts, length * SpawnStarts.NUMBERS);
        this.layerRisk = Arrays.copyOf(this.layerRisk, length * SpawnLayers.CATEGORIES);
        this.tickRisk = Arrays.copyOf(this.tickRisk, length);
        this.startRisk = Arrays.copyOf(this.startRisk, length);
    }

    /** The chunk may have more or fewer ticking blocks. */
    public void blocksChanged(final LevelChunk chunk) {
        if (this.lent && Crew.isOwner()) {
            this.waiting.add(() -> this.blocksChanged(chunk));
            return;
        }
        synchronized (this.lock()) {
            final int row = chunk.weft$row;
            this.blockRisk[row] = UNKNOWN;
            this.refreshTickRisk(row);
            this.tellPlan(row);
        }
    }

    /** {@code LevelChunk.weft$countRandomTicks} was here. */
    public void blocksCounted(final LevelChunk chunk) {
        if (this.lent && Crew.isOwner()) {
            this.waiting.add(() -> this.blocksCounted(chunk));
            return;
        }
        synchronized (this.lock()) {
            final int row = chunk.weft$row;
            final boolean unreported = this.blockRisk[row] != UNKNOWN && this.blockRisk[row] != chunk.weft$randomTickHazard;
            this.blockRisk[row] = chunk.weft$randomTickHazard;
            this.tickingSections[row] = chunk.weft$randomTickSections;
            for (long left = chunk.weft$randomTickSections; left != 0L; left &= left - 1) {
                final int section = Long.numberOfTrailingZeros(left);
                if (section < this.sections) { // all bits are set if there are too many sections
                    this.tickingBlocks[row * this.sections + section] = (short)chunk.getSections()[section].weft$ticks();
                }
            }
            this.refreshTickRisk(row);
            if (unreported) {
                this.tellPlan(row);
            }
        }
    }

    private void tellPlan(final int row) {
        if (this.previewed) {
            this.preview.ticksChanged(row);
        } else if (this.planned) {
            this.plan.changed(row);
        }
    }

    /** {@code LevelChunk.weft$spawnsAround} is not known any more. */
    public void reachChanged(final LevelChunk chunk) {
        if (this.lent && Crew.isOwner()) {
            this.waiting.add(() -> this.reachChanged(chunk));
            return;
        }
        synchronized (this.lock()) {
            final int row = chunk.weft$row;
            this.reach[row] = SpawnReach.UNKNOWN;
            this.reachUnknown = true;
            this.refreshLayers(row, this.startsOf(row));
            this.refresh(row);
        }
    }

    // ---- the inhabited time

    /** What the chunk's own number of ticks does not include yet. */
    public long inhabited(final LevelChunk chunk) {
        this.takeBack();
        final int row = chunk.weft$row;
        final byte[] near = this.near;
        if (row < 0 || row >= near.length || (near[row] & TICKS) == 0) { // plugins ask on any thread
            return 0L;
        }
        return this.inhabited - chunk.weft$inhabitedSince + (row <= this.row ? this.passing : 0L);
    }

    /** Before the number of ticks is written. */
    public void forgetInhabited(final LevelChunk chunk) {
        chunk.weft$inhabitedSince += this.inhabited(chunk);
    }

    private void settle(final LevelChunk chunk) {
        final long ticks = this.inhabited(chunk);
        chunk.weft$inhabitedSince += ticks;
        chunk.incrementInhabitedTime(ticks);
    }

    // ---- the players

    /** Before the spawning of a tick, and whenever other code may have run. {@code ServerPlayer.weft$fullCategories} must be up to date. */
    public void updateSpawns(final Players players) {
        synchronized (this.lock()) {
            players.forEach((player, around, nearX, nearZ, nearRadius, countX, countZ, countRadius) -> {
                // as in ChunkMap.anyPlayerCloseEnoughForSpawningInternal
                this.claim(around);
                this.markSpawns(player, around, nearX, nearZ, nearRadius, countX, countZ, countRadius);
            });
        }
    }

    private void markSpawns(final ServerPlayer player, final Around around, final int nearX, final int nearZ, final int nearRadius, final int countX, final int countZ, final int countRadius) {
        final PlayerNaturallySpawnCreaturesEvent event = player.playerNaturallySpawnedEvent;
        final double range = player.isSpectator() || event == null || event.isCancelled() ? 0.0
            : (double)((event.getSpawnRadius() << 4) * (event.getSpawnRadius() << 4));
        this.update(around.spawns, false, player, range, nearX, nearZ, nearRadius);
        this.updateFull(around, countX, countZ, countRadius, player.weft$fullCategories);
    }

    // ---- the players of an area, before the loop

    public LoopAhead ahead() {
        if (this.ahead == null) {
            this.ahead = new LoopAhead(this.area, this);
        }
        return this.ahead;
    }

    /** All marks of one player of the area, instead of {@link #begin} and {@link #updateSpawns}. Whoever has the table, see {@link LoopAhead}: nobody else writes a row meanwhile. */
    void mark(final ServerPlayer player, final Around around, final int nearX, final int nearZ, final int nearRadius, final int countX, final int countZ, final int countRadius) {
        this.claim(around);
        this.update(around.ticks, true, player, player.isSpectator() ? 0.0 : BLOCK_TICK_RANGE, nearX, nearZ, nearRadius);
        this.markSpawns(player, around, nearX, nearZ, nearRadius, countX, countZ, countRadius);
    }

    /** The same if nothing spawns: which chunks tick. */
    void markTicks(final ServerPlayer player, final Around around, final int nearX, final int nearZ, final int nearRadius, final int countX, final int countZ, final int countRadius) {
        this.claim(around);
        this.update(around.ticks, true, player, player.isSpectator() ? 0.0 : BLOCK_TICK_RANGE, nearX, nearZ, nearRadius);
    }

    /** Whoever runs the area gives the table to another thread, or has taken it back: then it hears what had to wait. */
    void lend(final boolean lent) {
        this.lent = lent;
        if (!lent && !this.waiting.isEmpty()) {
            for (int i = 0; i < this.waiting.size(); ++i) {
                this.waiting.get(i).run();
            }
            this.waiting.clear();
        }
    }

    boolean isLent() {
        return this.lent;
    }

    /** Before anything is read or written that the other thread writes too. */
    private void takeBack() {
        if (this.lent && Crew.isOwner()) {
            this.ahead.take();
        }
    }

    public Area area() {
        return this.area;
    }

    /** The marks of a player are in the table of his area. */
    private void claim(final Around around) {
        if (around.table != this) {
            around.leave();
            around.table = this;
        }
    }

    /** The player leaves the level. */
    public void remove(final Around around) {
        this.takeBack();
        around.table = null;
        synchronized (this.lock()) {
            this.updateFull(around, 0, 0, -1, 0);
            this.unmark(around.spawns, false);
            if (this.isFixed()) {
                this.afterwards.add(() -> this.unmark(around.ticks, true)); // the chunks of this tick are fixed
            } else {
                this.unmark(around.ticks, true);
            }
        }
    }

    private void unmark(final Disc disc, final boolean ticks) {
        for (int i = 0; i < 2 * disc.radius + 1; ++i) {
            this.markSpan(ticks, disc.from[i], disc.to[i], disc.chunkZ - disc.radius + i, -1);
        }
        disc.radius = -1;
    }

    private void update(final Disc disc, final boolean ticks, final ServerPlayer player, final double range, final int chunkX, final int chunkZ, final int radius) {
        final double x = player.getX();
        final double z = player.getZ();
        final boolean sameSquare = disc.chunkX == chunkX && disc.chunkZ == chunkZ && disc.radius == radius;
        if (sameSquare && disc.x == x && disc.z == z && disc.range == range) {
            return;
        }
        if (!sameSquare && disc.radius == radius && Math.abs(chunkZ - disc.chunkZ) <= radius && STEPS.on()) {
            this.shift(disc, ticks, chunkX, chunkZ);
        } else if (!sameSquare) {
            this.unmark(disc, ticks);
            disc.chunkX = chunkX;
            disc.chunkZ = chunkZ;
            disc.radius = radius;
            if (disc.from.length < 2 * radius + 1) {
                disc.from = new int[2 * radius + 1];
                disc.to = new int[2 * radius + 1];
                disc.until = new double[2 * radius + 1];
            }
            Arrays.fill(disc.from, chunkX);
            Arrays.fill(disc.to, chunkX - 1);
        }
        final boolean steps = STEPS.on();
        if (sameSquare && disc.range == range && steps) {
            disc.way += Math.sqrt((x - disc.x) * (x - disc.x) + (z - disc.z) * (z - disc.z));
            if (!(disc.way < LONGEST_WAY)) {
                disc.forgetWay();
            }
        } else {
            disc.forgetWay();
        }
        disc.x = x;
        disc.z = z;
        disc.range = range;
        if (disc.way < disc.least && !Weft.VERIFY) {
            return;
        }
        final double reach = Math.sqrt(range);
        double least = Double.MAX_VALUE;
        final int minX = chunkX - radius;
        final int maxX = chunkX + radius;
        final int closest = Math.clamp(Mth.floor(x) >> 4, minX, maxX); // if any chunk of a row is in range, this one is
        for (int i = 0; i < 2 * radius + 1; ++i) {
            final int rowZ = chunkZ - radius + i;
            // as in ChunkMap.euclideanDistanceSquared
            final double distanceZ = (double)((rowZ << 4) + 8) - z;
            final double left = distanceZ * distanceZ;
            final int oldFrom = disc.from[i];
            final int oldTo = disc.to[i];
            if (disc.way < disc.until[i]) {
                if (Weft.VERIFY) {
                    final boolean none = oldFrom > oldTo;
                    Verify.check("ticktable.steps", none ? !isIn(closest, x, left, range) : isIn(oldFrom, x, left, range) && isIn(oldTo, x, left, range)
                        && (oldFrom == minX || !isIn(oldFrom - 1, x, left, range)) && (oldTo == maxX || !isIn(oldTo + 1, x, left, range)), () -> player + " has another row " + rowZ + " than " + oldFrom + " to " + oldTo);
                }
                least = Math.min(least, disc.until[i]);
                continue;
            }
            int from = closest;
            int to = closest - 1;
            if (isIn(closest, x, left, range)) {
                from = Math.clamp(oldFrom, minX, closest);
                while (!isIn(from, x, left, range)) {
                    ++from;
                }
                while (from > minX && isIn(from - 1, x, left, range)) {
                    --from;
                }
                to = Math.clamp(oldTo, closest, maxX);
                while (!isIn(to, x, left, range)) {
                    --to;
                }
                while (to < maxX && isIn(to + 1, x, left, range)) {
                    ++to;
                }
            }
            if (steps) {
                final double next = disc.way - INEXACT + (from > to ? distance(closest, x, left) - reach : Math.min(
                    Math.min(reach - distance(from, x, left), reach - distance(to, x, left)),
                    Math.min(from > minX ? distance(from - 1, x, left) - reach : Double.MAX_VALUE, to < maxX ? distance(to + 1, x, left) - reach : Double.MAX_VALUE)));
                disc.until[i] = next;
                least = Math.min(least, next);
            }
            if (from == oldFrom && to == oldTo) {
                continue;
            }
            disc.from[i] = from;
            disc.to[i] = to;
            // both are intervals, so what is only in one of them is at most one piece on each side, or all of it
            if (oldFrom > oldTo || from > to || from > oldTo || oldFrom > to) {
                this.markSpan(ticks, oldFrom, oldTo, rowZ, -1);
                this.markSpan(ticks, from, to, rowZ, 1);
            } else {
                this.markSpan(ticks, from, oldFrom - 1, rowZ, 1);
                this.markSpan(ticks, oldTo + 1, to, rowZ, 1);
                this.markSpan(ticks, oldFrom, from - 1, rowZ, -1);
                this.markSpan(ticks, to + 1, oldTo, rowZ, -1);
            }
        }
        disc.least = steps ? least : -1.0;
    }

    /** The square goes with the player into another chunk: the marks stay in all rows that it still has. */
    private void shift(final Disc disc, final boolean ticks, final int chunkX, final int chunkZ) {
        final int rows = 2 * disc.radius + 1;
        final int by = chunkZ - disc.chunkZ; // row i + by becomes row i
        final int first = disc.chunkZ - disc.radius;
        for (int i = 0; i < rows; ++i) {
            if (i - by < 0 || i - by >= rows) {
                this.markSpan(ticks, disc.from[i], disc.to[i], first + i, -1);
            }
        }
        final int kept = rows - Math.abs(by);
        System.arraycopy(disc.from, Math.max(by, 0), disc.from, Math.max(-by, 0), kept);
        System.arraycopy(disc.to, Math.max(by, 0), disc.to, Math.max(-by, 0), kept);
        for (int i = by >= 0 ? kept : 0, end = by >= 0 ? rows : -by; i < end; ++i) {
            disc.from[i] = chunkX;
            disc.to[i] = chunkX - 1;
        }
        disc.chunkX = chunkX;
        disc.chunkZ = chunkZ;
    }

    private static double distance(final int chunkX, final double x, final double distanceZ) {
        final double distanceX = (double)((chunkX << 4) + 8) - x;
        return Math.sqrt(distanceX * distanceX + distanceZ);
    }

    private static boolean isIn(final int chunkX, final double x, final double distanceZ, final double range) {
        final double distanceX = (double)((chunkX << 4) + 8) - x;
        return distanceX * distanceX + distanceZ < range;
    }

    private void markSpan(final boolean ticks, final int fromX, final int toX, final int chunkZ, final int by) {
        for (int chunkX = fromX; chunkX <= toX; ++chunkX) {
            final Page page = this.page(chunkX, chunkZ);
            final int cell = cell(chunkX, chunkZ);
            final short[] marks = ticks ? page.ticks : page.spawns;
            marks[cell] += (short)by;
            if (marks[cell] == 0 || by > 0 && marks[cell] == 1) {
                this.refresh(page, cell);
            }
            if (by > 0) {
                ++page.uses;
            } else {
                this.release(page, chunkX, chunkZ);
            }
        }
    }

    private void updateFull(final Around around, final int chunkX, final int chunkZ, final int radius, final int full) {
        final boolean sameSquare = around.chunkX == chunkX && around.chunkZ == chunkZ && around.radius == radius;
        if (sameSquare && around.full == full) {
            return;
        }
        if (!STEPS.on()) {
            if (sameSquare) {
                this.markSquare(chunkX, chunkZ, radius, full, around.full, 0);
            } else {
                this.markSquare(around.chunkX, around.chunkZ, around.radius, 0, around.full, -1);
                this.markSquare(chunkX, chunkZ, radius, full, 0, 1);
            }
        } else {
            if (around.full != full && around.radius >= 0) {
                this.changeFull(around.chunkX, around.chunkZ, around.radius, full, around.full);
            }
            if (!sameSquare) { // what both squares have stays as it is
                this.markOnly(chunkX, chunkZ, radius, around.chunkX, around.chunkZ, around.radius, full, 0, 1);
                this.markOnly(around.chunkX, around.chunkZ, around.radius, chunkX, chunkZ, radius, 0, full, -1);
            }
        }
        around.chunkX = chunkX;
        around.chunkZ = chunkZ;
        around.radius = radius;
        around.full = full;
    }

    private void markSquare(final int centerX, final int centerZ, final int radius, final int added, final int removed, final int players) {
        for (int chunkZ = centerZ - radius; chunkZ <= centerZ + radius; ++chunkZ) {
            this.markRow(centerX - radius, centerX + radius, chunkZ, added, removed, players);
        }
    }

    /** The chunks of the first square that are not in the second one. */
    private void markOnly(final int centerX, final int centerZ, final int radius, final int otherX, final int otherZ, final int otherRadius, final int added, final int removed, final int players) {
        final int from = centerX - radius;
        final int to = centerX + radius;
        for (int chunkZ = centerZ - radius; chunkZ <= centerZ + radius; ++chunkZ) {
            if (chunkZ < otherZ - otherRadius || chunkZ > otherZ + otherRadius || from > otherX + otherRadius || to < otherX - otherRadius) {
                this.markRow(from, to, chunkZ, added, removed, players);
            } else {
                this.markRow(from, otherX - otherRadius - 1, chunkZ, added, removed, players);
                this.markRow(otherX + otherRadius + 1, to, chunkZ, added, removed, players);
            }
        }
    }

    private void markRow(final int fromX, final int toX, final int chunkZ, final int added, final int removed, final int players) {
        final long low = lanes(added) - lanes(removed);
        final long high = lanes(added >>> 4) - lanes(removed >>> 4);
        for (int chunkX = fromX; chunkX <= toX; ++chunkX) {
            final Page page = this.page(chunkX, chunkZ);
            final int cell = cell(chunkX, chunkZ);
            page.counts[cell] += (short)players;
            page.fullLow[cell] += low;
            page.fullHigh[cell] += high;
            this.refresh(page, cell);
            if (players > 0) {
                ++page.uses;
            } else if (players < 0) {
                this.release(page, chunkX, chunkZ);
            }
        }
    }

    private static final long LANE_MOST = 0x7FFF7FFF7FFF7FFFL;
    private static final long LANE_TOP = ~LANE_MOST;

    /** For a player who stays where he is. In a crowd there is nearly always somebody else for whom the same is full, so only few chunks see a difference. */
    private void changeFull(final int centerX, final int centerZ, final int radius, final int added, final int removed) {
        final long low = lanes(added) - lanes(removed);
        final long high = lanes(added >>> 4) - lanes(removed >>> 4);
        for (int chunkZ = centerZ - radius; chunkZ <= centerZ + radius; ++chunkZ) {
            for (int chunkX = centerX - radius; chunkX <= centerX + radius; ) {
                final Page page = this.page(chunkX, chunkZ);
                final int to = Math.min(centerX + radius, chunkX | 31);
                final int first = cell(chunkX, chunkZ);
                final int end = first + to - chunkX + 1;
                final long[] lows = page.fullLow;
                final long[] highs = page.fullHigh;
                long different = 0L; // a lane has its highest bit if it was 0 or is
                for (int cell = first; cell < end; ++cell) {
                    final long before = lows[cell];
                    final long now = before + low;
                    lows[cell] = now;
                    different |= before + LANE_MOST ^ now + LANE_MOST;
                }
                for (int cell = first; cell < end; ++cell) {
                    final long before = highs[cell];
                    final long now = before + high;
                    highs[cell] = now;
                    different |= before + LANE_MOST ^ now + LANE_MOST;
                }
                if ((different & LANE_TOP) != 0L) {
                    for (int cell = first; cell < end; ++cell) {
                        this.refreshFull(page, cell);
                    }
                }
                chunkX = to + 1;
            }
        }
    }

    private void refreshFull(final Page page, final int cell) {
        final int row = page.row[cell] - 1;
        if (row >= 0) {
            final int full = page.counts[cell] == 0 ? -1 : usedLanes(page.fullLow[cell]) | usedLanes(page.fullHigh[cell]) << 4;
            if (full != this.full[row]) {
                this.full[row] = full;
                this.refreshStartRisk(row);
            }
        }
    }

    /** A 1 in lane i for bit i of the lowest four. */
    private static long lanes(final int bits) {
        return (bits & 1L) | (bits & 2L) << 15 | (bits & 4L) << 30 | (bits & 8L) << 45;
    }

    /** Bit i is set if lane i is not 0. */
    private static int usedLanes(final long lanes) {
        return ((lanes & 0xFFFFL) != 0L ? 1 : 0) | ((lanes & 0xFFFF0000L) != 0L ? 2 : 0) | ((lanes & 0xFFFF00000000L) != 0L ? 4 : 0) | (lanes >>> 48 != 0L ? 8 : 0);
    }

    // ---- pages

    private static int cell(final int chunkX, final int chunkZ) {
        return (chunkZ & 31) << 5 | chunkX & 31;
    }

    private Page page(final int chunkX, final int chunkZ) {
        final long key = CoordinateUtils.getChunkKey(chunkX >> 5, chunkZ >> 5);
        if (this.lastPage != null && this.lastKey == key) {
            return this.lastPage;
        }
        Page page = this.pages.get(key);
        if (page == null) {
            this.pages.put(key, page = new Page());
        }
        this.lastPage = page;
        this.lastKey = key;
        return page;
    }

    private void release(final Page page, final int chunkX, final int chunkZ) {
        if (--page.uses == 0) {
            this.pages.remove(CoordinateUtils.getChunkKey(chunkX >> 5, chunkZ >> 5));
            this.lastPage = null;
        }
    }

    // ---- the risks

    /** The marks of this chunk changed. */
    private void refresh(final Page page, final int cell) {
        final int row = page.row[cell] - 1;
        if (row < 0) {
            return;
        }
        final boolean ticked = (this.near[row] & TICKS) != 0;
        final boolean ticks = page.ticks[cell] != 0;
        if (ticks != ticked) {
            final LevelChunk chunk = this.chunks[row];
            if (ticks) {
                chunk.weft$inhabitedSince = this.inhabited;
            } else {
                this.settle(chunk);
            }
        }
        this.near[row] = (byte)((ticks ? TICKS : 0) | (page.spawns[cell] != 0 ? SPAWNS : 0));
        this.full[row] = page.counts[cell] == 0 ? -1 : usedLanes(page.fullLow[cell]) | usedLanes(page.fullHigh[cell]) << 4;
        this.refresh(row);
    }

    private void refresh(final int row) {
        this.refreshTickRisk(row);
        this.refreshStartRisk(row);
    }

    private void refreshTickRisk(final int row) {
        this.tickRisk[row] = (this.near[row] & TICKS) == 0 ? 0.0
            : this.speed <= 0 ? this.thunder : (this.blockRisk[row] + this.iceRisk(row)) * this.speed + this.thunder;
    }

    private void refreshStartRisk(final int row) {
        double risk = this.allStarts && this.mayStart(row) ? UNKNOWN : 0.0;
        for (int left = this.open(row); left != 0; left &= left - 1) {
            risk += this.startRisk(row, Integer.numberOfTrailingZeros(left));
        }
        this.startRisk[row] = risk;
    }

    private void setStarts(final int row, @Nullable final SpawnStarts starts) {
        final int from = row * SpawnStarts.NUMBERS;
        if (starts == null) {
            Arrays.fill(this.starts, from, from + SpawnStarts.NUMBERS, UNKNOWN);
        } else {
            System.arraycopy(starts.risks(), 0, this.starts, from, SpawnStarts.NUMBERS);
        }
        this.refreshLayers(row, starts);
    }

    private void refreshLayers(final int row, @Nullable final SpawnStarts starts) {
        final SpawnLayers layers = this.layersOf(row);
        for (int i = 0; i < SpawnLayers.CATEGORIES; ++i) {
            this.layerRisk[row * SpawnLayers.CATEGORIES + i] = starts == null ? UNKNOWN : Hazard.of(layers.chance(i, starts.chances()));
        }
    }
}
