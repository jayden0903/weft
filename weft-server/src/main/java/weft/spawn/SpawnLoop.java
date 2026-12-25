package weft.spawn;

import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.common.misc.NearbyPlayers;
import ca.spottedleaf.moonrise.common.util.SimpleThreadUnsafeRandom;
import com.destroystokyo.paper.event.entity.PreCreatureSpawnEvent;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BiomeTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.border.BorderStatus;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.RandomSupport;
import org.bukkit.craftbukkit.util.CraftSpawnCategory;
import org.bukkit.entity.SpawnCategory;
import weft.MainEpoch;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.engine.WeftAbort;
import weft.area.Area;
import weft.entity.PlayerIndex;
import weft.world.CellMasks;
import weft.world.ChunkPreview;
import weft.world.Hazard;
import weft.world.LoopAhead;
import weft.world.TickTable;

/**
 * Natural spawning for the chunks of one level, with per-player mob caps. For 20 players Paper starts about 4,000 spawn
 * attempts per tick, and about one of them spawns a mob. This makes the same attempts, but finds out sooner that one is hopeless.
 *
 * <ul>
 * <li>{@code spawncaps}: a player knows which categories are full around him and marks them in the {@link PlayerGrid},
 * so a chunk does not compare the limits and counts of every category and player. Same result as Paper.</li>
 * <li>{@code spawnreach}: see {@link SpawnReach}. No attempt for a category that has no mobs in any biome around.</li>
 * <li>{@code spawnstart}: attempts that start inside solid rock, or at a height where no mob of the category can spawn, end
 * right after the draw of the position. The position comes from another random generator, so other mobs spawn than with
 * Paper's code, but with the same probabilities.</li>
 * <li>{@code spawnwalk}: see {@link SpawnWalk}. Same probabilities too.</li>
 * </ul>
 * The second and the third need the first, the last needs the third.
 *
 * <p>Most of the time goes into waiting for memory, because a chunk was last touched a tick ago. So the start positions are drawn for
 * a few chunks at a time, see {@link #drawAhead}.</p>
 *
 * <p>With the {@link TickTable} all of that is done for the whole level at once: the table knows which chunks and categories may
 * spawn and how likely a start is that does not end at once, so only the chunks with such a start are visited.</p>
 *
 * <p>An attempt has no effect before PreCreatureSpawnEvent. While a plugin listens to it, only those attempts are dropped
 * here that Paper gives up before the event.</p>
 */
public final class SpawnLoop {

    public static final Switch CAPS = Switch.of("spawncaps", true);
    public static final Switch START = Switch.of("spawnstart", true);
    public static final Switch LAYERS = Switch.of("spawnlayers", true);

    private static final MobCategory[] CATEGORIES = MobCategory.values();
    private static final int SPAWNING = (1 << MobCategory.MISC.ordinal()) - 1; // a bit per category that can spawn
    private static final int GROUP = 16;
    /** Until their turn comes the chunks draw every start. */
    private static final int COUNTS_PER_TICK = 64;

    private final ServerLevel level;
    private final SpawnTables tables;
    /** Null for the whole level. Else the players of the area whose chunks this is for: only their caps count, and only their marks are written. */
    @Nullable
    private final Supplier<? extends Iterable<ServerPlayer>> own;
    private final TickTable.Players squares;
    @Nullable
    private final TickTable ofArea;
    private final MobCount mobCount;
    private final PlayerGrid tickGrid = new PlayerGrid(false);
    private final PlayerGrid spawnGrid = new PlayerGrid(true);
    private final SimpleThreadUnsafeRandom random = new SimpleThreadUnsafeRandom(RandomSupport.generateUniqueSeed());
    private final SpawnReach reach;
    private final SpawnWalk walk;
    // for a ChunkPreview
    private final SimpleThreadUnsafeRandom seeded = new SimpleThreadUnsafeRandom(0L); // of one attempt
    private final SpawnWalk seededWalk;
    private final WalkCheck walkCheck; // only in the verify mode
    private final SpawnTrial trial; // only in that test
    private final Hazard hazard = new Hazard(this.random); // of the starts that do not end at once
    private final SpawnStarts.Counter counter;
    /** The tick in which the tables and {@link #reach} were brought up to date. */
    private int updatedAt = -1;

    // valid during the chunk loop of one tick
    private NaturalSpawner.SpawnState state;
    private List<MobCategory> categories;
    private int wanted; // a bit per category
    @Nullable
    private TickTable table; // null if every chunk is visited
    private int tablesVersion; // what the table was told
    private int layered; // the categories whose starts are drawn by layer, a bit per category
    private int countsLeft;
    private final int[] startIndex = new int[CATEGORIES.length];
    private final int[] limits = new int[CATEGORIES.length];
    private boolean capsUsable;
    private boolean observed;
    private boolean useReach;
    private int epoch;

    // of an area: what the marks of its players in the table were made from the last time
    private final int[] markedLimits = new int[CATEGORIES.length];
    private int markedAt;
    private boolean haveMarks;

    // the start positions that are drawn ahead
    private List<LevelChunk> chunks;
    private int next; // index of the next chunk
    private int groupStart;
    private int groupEnd;
    private final int[] drawnFor = new int[GROUP]; // a bit per category
    private final long[] draws = new long[GROUP * CATEGORIES.length];
    private final int[] likelyY = new int[GROUP * CATEGORIES.length];
    private long touched; // written so that the compiler keeps the reads

    public SpawnLoop(final ServerLevel level) {
        this(level, new SpawnTables(level), null, visitor -> level.moonrise$getNearbyPlayers().weft$forEachAround(visitor), null);
    }

    /**
     * For an area. What is read of the whole level, the spawn tables and which biomes have changed, is brought up to date by the one of the level, at the front.
     *
     * @param home that of the level
     */
    public SpawnLoop(final SpawnLoop home, final TickTable table, final Supplier<? extends Iterable<ServerPlayer>> own, final TickTable.Players squares) {
        this(home.level, home.tables, own, squares, table);
    }

    private SpawnLoop(final ServerLevel level, final SpawnTables tables, @Nullable final Supplier<? extends Iterable<ServerPlayer>> own, final TickTable.Players squares, @Nullable final TickTable ofArea) {
        this.level = level;
        this.tables = tables;
        this.own = own;
        this.squares = squares;
        this.ofArea = ofArea;
        this.mobCount = new MobCount(level);
        this.reach = new SpawnReach(level, this.tables, ofArea);
        this.walk = new SpawnWalk(level, this.random, level.random);
        this.seededWalk = new SpawnWalk(level, this.seeded, this.seeded);
        this.walkCheck = Weft.VERIFY ? new WalkCheck(level) : null;
        this.trial = SpawnTrial.ROUNDS > 0 ? new SpawnTrial(level, this) : null;
        this.counter = new SpawnStarts.Counter(level);
    }

    /** NaturalSpawner.createState with counts per player, which must be 0 before. */
    public NaturalSpawner.SpawnState countMobs(final int spawnableChunks, final NaturalSpawner.ChunkGetter chunks) {
        return this.countMobs(spawnableChunks, chunks, false);
    }

    /** @param inAreas see {@link MobLedger#createState}; only with the ledger */
    public NaturalSpawner.SpawnState countMobs(final int spawnableChunks, final NaturalSpawner.ChunkGetter chunks, final boolean inAreas) {
        this.tables.update();
        final NaturalSpawner.SpawnState state;
        if (MobLedger.SWITCH.on()) {
            this.reach.update();
            this.updatedAt = net.minecraft.server.MinecraftServer.currentTick;
            state = this.level.weft$mobLedger.createState(spawnableChunks, this.tables, this.reach, inAreas);
        } else {
            state = this.mobCount.createState(spawnableChunks, this.tables);
        }
        if (Weft.VERIFY) {
            this.mobCount.verify(state, chunks);
        }
        return state;
    }

    /** Server thread, before the areas run: what a plugin has changed about the spawns of the level. */
    public void front() {
        if (this.updatedAt != net.minecraft.server.MinecraftServer.currentTick) { // else it was done to count the mobs, a moment ago
            this.tables.update();
            this.reach.update();
        }
    }

    /** The random numbers of an area must not depend on what others have drawn. */
    public void seed(final long seed) {
        this.random.setSeed(seed);
    }

    /** The chunks that are close enough to a player for block ticks. */
    public PlayerGrid tickGrid() {
        this.tickGrid.update(this.level.moonrise$getNearbyPlayers());
        return this.tickGrid;
    }

    /** Call this before the chunk loop of a tick, and then {@link #spawn} for each of the chunks in this order. */
    public void start(final NaturalSpawner.SpawnState state, final List<MobCategory> categories, final List<LevelChunk> chunks) {
        if (this.trial != null) {
            this.trial.tick(chunks);
        }
        this.begin(state, categories, chunks);
    }

    /** The same if the table visits the chunks. */
    public void start(final NaturalSpawner.SpawnState state, final List<MobCategory> categories, final TickTable table) {
        if (this.trial != null) {
            this.trial.tick(table);
        }
        this.begin(state, categories, table);
    }

    void begin(final NaturalSpawner.SpawnState state, final List<MobCategory> categories, final TickTable table) {
        this.table = table;
        this.countsLeft = COUNTS_PER_TICK;
        this.begin(state, categories);
        table.learnReach(this.reach);
    }

    void begin(final NaturalSpawner.SpawnState state, final List<MobCategory> categories, final List<LevelChunk> chunks) {
        this.table = null;
        this.chunks = chunks;
        this.next = 0;
        this.groupEnd = 0;
        this.begin(state, categories);
    }

    private void begin(final NaturalSpawner.SpawnState state, final List<MobCategory> categories) {
        this.state = state;
        this.categories = categories;
        this.wanted = 0;
        for (final MobCategory category : categories) {
            this.wanted |= 1 << category.ordinal();
        }
        this.refresh();
        if (this.useReach) {
            this.reach.tick();
        }
    }

    /** Between two ticks: some of the next tick's work that does not depend on when it is done, see {@link weft.world.Pause}. */
    public void prepare(final TickTable table, final long until) {
        if (this.useReach) {
            this.reach.checkAhead();
        }
        for (int row = -1; System.nanoTime() < until && (row = table.nextUncounted(row + 1, this.tables.version())) >= 0; ) {
            final LevelChunk chunk = table.chunk(row);
            chunk.weft$setStarts(this.counter.count(chunk, this.tables));
        }
    }

    /** Call this after the chunk loop. Without per-player mob caps the state knows the players, and the next start may be far away. */
    public void end() {
        this.state = null;
        this.table = null;
        this.chunks = null;
    }

    /** Reads everything again that a plugin may have changed. */
    private void refresh() {
        ChunkPreview.pauseReaders();
        this.epoch = MainEpoch.now();
        this.observed = isObserved();
        this.readLimits();
        final NearbyPlayers nearbyPlayers = this.level.moonrise$getNearbyPlayers();
        final boolean marked = this.areMarksRight();
        if (this.capsUsable) {
            if (!marked) {
                for (final ServerPlayer player : this.own == null ? nearbyPlayers.weft$players() : this.own.get()) {
                    player.weft$fullCategories = this.fullCategories(player);
                }
            }
            if (this.own == null && (START.on() || SpawnReach.SWITCH.on())) {
                this.tables.update();
            }
        }
        this.useReach = this.capsUsable && SpawnReach.SWITCH.on();
        if (this.useReach) {
            this.reach.update();
        }
        if (this.table == null) {
            this.spawnGrid.update(nearbyPlayers);
        } else {
            this.updateTable(marked);
        }
    }

    private void readLimits() {
        this.capsUsable = CAPS.on() && this.level.paperConfig().entities.spawning.perPlayerMobSpawns && !this.level.captureTreeGeneration;
        for (int left = SPAWNING; left != 0; left &= left - 1) {
            final int category = Integer.numberOfTrailingZeros(left);
            this.limits[category] = this.limit(CATEGORIES[category]);
            // NaturalSpawner.spawnForChunk takes a difference of that size for "no player", so leave that case to it
            this.capsUsable &= this.limits[category] != Integer.MAX_VALUE;
        }
    }

    // ---- the marks of the players of an area, see LoopAhead

    /** Whoever runs the area, before another thread calls {@link #findFull}: reads the limits. Whether the marks can be made now. */
    public boolean mayMarkAhead() {
        this.readLimits();
        System.arraycopy(this.limits, 0, this.markedLimits, 0, this.limits.length);
        this.haveMarks = false;
        return this.capsUsable;
    }

    /** Whether the limits are still those that {@link #mayMarkAhead} has read. */
    public boolean areLimitsAsMarked() {
        this.readLimits();
        return this.capsUsable && Arrays.equals(this.limits, this.markedLimits);
    }

    /** Which categories are full for this player. Any thread, while nobody reads the limits. */
    public void findFull(final ServerPlayer player) {
        player.weft$fullCategories = this.fullCategories(player);
    }

    /** All players of the area have their marks now. */
    public void haveMarked() {
        System.arraycopy(this.limits, 0, this.markedLimits, 0, this.limits.length);
        this.markedAt = this.ofArea.area().playerMarks;
        this.haveMarks = this.capsUsable;
    }

    /** Whether nothing has changed that they were made from: then nobody goes to the players again, which is as dear as all the attempts of a tick. */
    private boolean areMarksRight() {
        return this.haveMarks && this.capsUsable && this.markedAt == this.ofArea.area().playerMarks && LoopAhead.isOn(this.ofArea) && Arrays.equals(this.limits, this.markedLimits);
    }

    /** The server has counted a mob of this category for these players. */
    public static void counted(final ServerPlayer[] players, final int size, final int category) {
        for (int i = 0; i < size; ++i) {
            final ServerPlayer player = players[i];
            final Area area = player.weft$area;
            if (area != null && (player.weft$fullCategories >> category & 1) == 0 && area.current().table() != null && area.current().spawnLoop().isFull(player, category)) {
                Area.marksChange(player);
            }
        }
    }

    private boolean isFull(final ServerPlayer player, final int category) {
        return this.limits[category] - (player.mobCounts[category] + player.mobBackoffCounts[category]) <= 0;
    }

    // ----

    private void updateTable(final boolean marked) {
        if (this.tablesVersion != this.tables.version()) {
            this.tablesVersion = this.tables.version();
            this.table.forgetSpawns(this.tablesVersion);
        }
        for (int category = 0; category < CATEGORIES.length; ++category) {
            this.startIndex[category] = this.tableOf(CATEGORIES[category]) == null ? SpawnStarts.ANY_HEIGHT : category;
        }
        final SpawnTables.Table axolotls = this.tableOf(MobCategory.AXOLOTLS);
        final SpawnTables.Table fish = this.tableOf(MobCategory.WATER_AMBIENT);
        this.layered = !LAYERS.on() ? 0 : (axolotls == null || hasAnyHeight(axolotls) ? 1 << MobCategory.AXOLOTLS.ordinal() : 0)
            | (canWalk(fish) && hasAnyHeight(fish) ? 1 << MobCategory.WATER_AMBIENT.ordinal() : 0);
        this.table.setSpawning(this.wanted, this.startIndex, this.layered, !this.capsUsable || !this.useReach);
        if (!marked) {
            this.table.updateSpawns(this.squares);
            if (this.ofArea != null) {
                this.haveMarked();
            }
        }
    }

    /** Null if a plugin may see an attempt that starts at the wrong height, or if the limits are not known. */
    @Nullable
    private SpawnTables.Table tableOf(final MobCategory category) {
        return this.observed ? null : this.tables.of(category);
    }

    /** As in NaturalSpawner.spawnForChunk. */
    private int limit(final MobCategory category) {
        final SpawnCategory bukkit = CraftSpawnCategory.toBukkit(category);
        return CraftSpawnCategory.isValidForLimits(bukkit) ? this.level.getWorld().getSpawnLimit(bukkit) : category.getMaxInstancesPerChunk();
    }

    /** Of all categories, also those that are not wanted in this tick: the fewer changes, the less the table has to do. */
    private int fullCategories(final ServerPlayer player) {
        int full = 0;
        for (int left = SPAWNING; left != 0; left &= left - 1) {
            final int category = Integer.numberOfTrailingZeros(left);
            if (this.isFull(player, category)) {
                full |= 1 << category;
            }
        }
        return full;
    }

    /** The risk of the attempts for the {@link TickTable}. */
    public Hazard hazard() {
        return this.hazard;
    }

    /** Whether changes of the biomes are read in this tick. */
    public boolean looksAfterReach() {
        return this.useReach;
    }

    public void refreshIfNeeded() {
        if (this.epoch != MainEpoch.now()) {
            this.refresh();
        }
    }

    /**
     * Makes those of the chunk's attempts that do not end at the start, after the hazard found out that there is one or that the
     * chunk has to be looked at.
     */
    public void spawn(final TickTable table, final int row, final LevelChunk chunk) {
        this.spawn(table, row, chunk, 0);
    }

    /** The same for the categories from {@code first} on. */
    public void spawn(final TickTable table, final int row, final LevelChunk chunk, final int first) {
        for (int left = this.wanted & -1 << first; left != 0; left &= left - 1) {
            this.refreshIfNeeded();
            if (!this.capsUsable || !this.useReach) {
                this.spawnAsPaper(chunk, left);
                return;
            }
            final int category = Integer.numberOfTrailingZeros(left);
            if ((table.open(row) >> category & 1) == 0) {
                continue;
            }
            if (table.startRisk(row, category) == TickTable.UNKNOWN) {
                if (this.countsLeft == 0) {
                    if (this.isInBorder(chunk)) {
                        this.attempt(chunk, CATEGORIES[category], this.random.nextLong());
                    }
                    continue;
                }
                --this.countsLeft;
                chunk.weft$setStarts(this.counter.count(chunk, this.tables));
            }
            if (this.hazard.hits(table.startRisk(row, category))) {
                this.startAnywhere(table, row, chunk, CATEGORIES[category], this.random, this.walk);
            }
        }
    }

    // ---- attempts with a seed of their own

    /** Whether the attempts of this tick can be drawn ahead and tried out with {@link #tryAttempt}. */
    public boolean mayTryAhead() {
        final WorldBorder border = this.level.getWorldBorder();
        // Outside of the border the spawn point depends on the surface, and a border that moves gives another answer each time.
        return !this.observed && this.capsUsable && this.useReach && this.level.weft$indexPlayers() && border.getStatus() == BorderStatus.STATIONARY
            && border.isWithinBounds(this.level.getLevelData().getSpawnPos());
    }

    /** The attempt with this seed. */
    public void attempt(final TickTable table, final int row, final int category, final long seed) {
        this.seeded.setSeed(seed);
        this.attempt(table, row, category, this.seeded, this.seededWalk);
    }

    /** The same without spawning anything, on any thread of a parallel loop. Returns how many chunks away it looked at blocks, or -1 if a mob may spawn. */
    public int tryAttempt(final TickTable table, final int row, final int category, final long seed, final SpawnTry walk) {
        if (!table.areStartsKnown(row) || !canWalk(this.tableOf(CATEGORIES[category]))) {
            return -1;
        }
        walk.begin(seed);
        try {
            this.attempt(table, row, category, walk.random, walk);
            return walk.result();
        } catch (final WeftAbort needsMainThread) {
            return -1;
        }
    }

    /** Reads what the first draw of the attempt with this seed will read. */
    public long fetch(final LevelChunk chunk, final long seed, final RandomSource random) {
        random.setSeed(seed);
        final SpawnStarts starts = chunk.weft$starts;
        return this.startY(chunk, random.nextLong()) + (starts == null ? 0L : starts.solid()[0]);
    }

    private void attempt(final TickTable table, final int row, final int category, final RandomSource random, final SpawnWalk walk) {
        this.startAnywhere(table, row, table.chunk(row), CATEGORIES[category], random, walk);
    }

    // ----

    private void spawnAsPaper(final LevelChunk chunk, final int wanted) {
        ChunkPreview.pauseReaders();
        if (this.isInBorder(chunk) && this.level.getChunkSource().chunkMap.anyPlayerCloseEnoughForSpawning(chunk.getPos(), true)) {
            NaturalSpawner.spawnForChunk(this.level, chunk, this.state, wanted == this.wanted ? this.categories
                : this.categories.stream().filter(category -> (wanted >> category.ordinal() & 1) != 0).toList());
        }
    }

    /**
     * An attempt at one of the positions that do not end it. Each of them is as likely as with Paper's draw.
     */
    private void startAnywhere(final TickTable rows, final int row, final LevelChunk chunk, final MobCategory category, final RandomSource random, final SpawnWalk walk) {
        final SpawnTables.Table table = this.tableOf(category);
        final int minY = table == null ? Integer.MIN_VALUE : table.minY();
        final int maxY = table == null ? Integer.MAX_VALUE : table.maxY();
        final int minX = rows.chunkX(row) << 4;
        final int minZ = rows.chunkZ(row) << 4;
        final PlayerIndex.Slots players = SpawnRange.SWITCH.on() && canWalk(table) && table.range() != null ? this.level.weft$playerSlots(null) : null;
        final SpawnRange range = players == null ? null : table.range();
        double likely = 1.0; // at least the chance that the attempt gets close enough to a player, wherever it starts in the chunk
        if (range != null) {
            if (Weft.VERIFY && walk == this.walk) {
                range.verify(this.random);
            }
            likely = range.chance(range.radius(players.distanceToBox(minX, minY, minZ, minX + 16, maxY, minZ + 16)), SpawnWalk.PACKS);
            if (likely < 1.0 && random.nextDouble() >= likely) {
                return; // without a look at the chunk
            }
        }
        if (!this.isInBorder(chunk)) {
            return;
        }
        final SpawnStarts starts = chunk.weft$starts;
        final SpawnLayers layers = rows.layers(row, category.ordinal()); // null if the category can spawn in all
        final boolean fish = category == MobCategory.WATER_AMBIENT;
        final long sections = layers == null ? -1L : fish ? layers.fish() : layers.axolotls();
        final long manyFish = layers == null || !fish ? -1L : layers.manyFish();
        final double fewFishChance = (sections & manyFish) == 0L ? 1.0 : SpawnWalk.ANY_FISH; // compared with the other sections
        for (int tries = 0; tries < 1_000_000; ++tries) {
            final long draw = random.nextLong();
            final int x = startX(draw);
            final int z = startZ(draw);
            final int y = this.startY(chunk, draw);
            if (starts.isOpen(this.level, x, y, z, minY, maxY, sections)) {
                final boolean fewFish = !SpawnLayers.has(manyFish, (y >> 4) - this.level.getMinSectionY());
                if (fewFish && fewFishChance < 1.0 && random.nextDouble() >= fewFishChance) {
                    continue;
                }
                final BlockPos pos = new BlockPos(minX | x, y, minZ | z);
                final int packs = fewFish ? SpawnWalk.packsWithFish(random) : SpawnWalk.ALL_PACKS;
                int radius = 0;
                if (range != null) {
                    radius = range.radius(players.distanceToBox(pos.getX() + 0.5, y, pos.getZ() + 0.5, pos.getX() + 0.5, y, pos.getZ() + 0.5));
                    if (radius > 0 && random.nextDouble() * likely >= range.chance(radius, Integer.bitCount(packs))) {
                        return;
                    }
                }
                if (fewFish) {
                    walk.run(chunk, category, table, pos, packs, true, radius, radius > 0, this.state, () -> this.maxSpawns(chunk, category));
                } else {
                    this.walkFrom(chunk, category, table, pos, radius, walk);
                }
                return;
            }
        }
        if (Weft.VERIFY) { // the chance was wrong
            Verify.check("spawnstarts.found", false, () -> category + " in " + chunk.getPos());
        }
    }

    /** As WorldBorder.isWithinBounds(ChunkPos). */
    private boolean isInBorder(final LevelChunk chunk) {
        final int minX = chunk.locX << 4;
        final int minZ = chunk.locZ << 4;
        return this.level.getWorldBorder().isWithinBounds(minX, minZ) && this.level.getWorldBorder().isWithinBounds(minX + 15, minZ + 15);
    }

    /** NaturalSpawner.spawnForChunk, if the chunk is inside the world border and close enough to a player. */
    public void spawn(final LevelChunk chunk) {
        if (this.epoch != MainEpoch.now()) {
            this.refresh();
        }
        if (this.next == this.groupEnd) {
            this.drawAhead();
        }
        final int inGroup = this.next++ - this.groupStart;
        if (!this.isNear(chunk)) {
            return;
        }
        // Nothing can reopen a category before the first attempt. After it a plugin may have, so the later ones ask again.
        int open = this.capsUsable ? this.openCategories(chunk) : 0;
        if (this.capsUsable && open == 0) {
            return;
        }
        if (!this.isInBorder(chunk)) {
            return;
        }
        for (int left = this.wanted; left != 0; left &= left - 1) {
            if (this.epoch != MainEpoch.now()) {
                this.refresh();
                open = this.capsUsable ? this.openCategories(chunk) : 0;
            }
            if (!this.capsUsable) {
                final int rest = left;
                NaturalSpawner.spawnForChunk(this.level, chunk, this.state, rest == this.wanted ? this.categories
                    : this.categories.stream().filter(category -> (rest >> category.ordinal() & 1) != 0).toList());
                return;
            }
            final int category = Integer.numberOfTrailingZeros(left);
            if ((open >> category & 1) != 0) {
                final boolean drawn = (this.drawnFor[inGroup] >> category & 1) != 0;
                this.attempt(chunk, CATEGORIES[category], drawn ? this.draws[inGroup * CATEGORIES.length + category] : this.random.nextLong());
            }
        }
    }

    /**
     * Draws the start positions for the next chunks and reads what {@link #attempt} will read of them, one kind of object after the
     * other. No branch depends on what is read, so the processor waits for all chunks at once and not for one after the
     * other. Only the random numbers are kept. Until it is a chunk's turn the world may change, so everything else is read again then.
     */
    private void drawAhead() {
        this.groupStart = this.groupEnd;
        this.groupEnd = Math.min(this.groupStart + GROUP, this.chunks.size());
        final int size = this.groupEnd - this.groupStart;
        if (!this.capsUsable || !START.on()) {
            Arrays.fill(this.drawnFor, 0);
            return;
        }
        for (int i = 0; i < size; ++i) {
            final LevelChunk chunk = this.chunks.get(this.groupStart + i);
            this.drawnFor[i] = this.openCategories(this.spawnGrid.marks(chunk.locX, chunk.locZ)) & this.reachable(chunk);
        }
        for (int i = 0; i < size; ++i) {
            final LevelChunk chunk = this.chunks.get(this.groupStart + i);
            for (int left = this.drawnFor[i]; left != 0; left &= left - 1) {
                final int index = i * CATEGORIES.length + Integer.numberOfTrailingZeros(left);
                final long draw = this.random.nextLong();
                this.draws[index] = draw;
                this.likelyY[index] = this.startY(chunk, draw);
            }
        }
        long touched = 0L;
        for (int i = 0; i < size; ++i) {
            final LevelChunkSection[] sections = this.chunks.get(this.groupStart + i).getSections();
            for (int left = this.drawnFor[i]; left != 0; left &= left - 1) {
                final int section = (this.likelyY[i * CATEGORIES.length + Integer.numberOfTrailingZeros(left)] >> 4) - this.level.getMinSectionY();
                if (section < sections.length) {
                    touched += sections[section].weft$solidQuarts();
                }
            }
        }
        this.touched = touched;
    }

    // NaturalSpawner.getRandomPosWithin, with one draw of 64 bits: 4 for x, 4 for z, and the low 32 for the height

    private static int startX(final long draw) {
        return (int)(draw >>> 60);
    }

    private static int startZ(final long draw) {
        return (int)(draw >>> 56) & 15;
    }

    private int startY(final LevelChunk chunk, final long draw) {
        final int minY = this.level.getMinY();
        final int top = chunk.weft$surface.getFirstAvailable(startX(draw), startZ(draw));
        return minY + (int)((draw & 0xFFFFFFFFL) * (top - minY + 1) >>> 32); // as SimpleThreadUnsafeRandom.nextInt(bound)
    }

    private boolean isNear(final LevelChunk chunk) {
        final ChunkMap chunkMap = this.level.getChunkSource().chunkMap;
        if (!PlayerGrid.SWITCH.on()) {
            return chunkMap.anyPlayerCloseEnoughForSpawning(chunk.getPos(), true);
        }
        final boolean near = (this.spawnGrid.marks(chunk.locX, chunk.locZ) & PlayerGrid.NEAR) != 0L;
        if (Weft.VERIFY) {
            Verify.check("spawngrid.spawn", near == chunkMap.anyPlayerCloseEnoughForSpawning(chunk.getPos(), true), () -> chunk.getPos().toString());
        }
        return near;
    }

    /** The wanted categories that are full for no player who counts the mobs of this chunk and that have mobs around it. */
    private int openCategories(final LevelChunk chunk) {
        final int open = this.openCategories(this.spawnGrid.marks(chunk.locX, chunk.locZ));
        if (Weft.VERIFY) {
            this.verifyCaps(chunk, open);
        }
        return open == 0 ? 0 : this.reachableOf(open, chunk);
    }

    private void verifyCaps(final LevelChunk chunk, final int open) {
        for (final MobCategory category : this.categories) {
            final int maxSpawns = this.maxSpawns(chunk, category);
            Verify.check("spawncaps", (open >> category.ordinal() & 1) != 0 == maxSpawns > 0, () -> chunk.getPos() + " " + category + ": " + maxSpawns);
        }
    }

    /** @param open  the wanted categories with room for more mobs in the opinion of the table */
    public void verify(final LevelChunk chunk, final int open, final int reach) {
        if (this.capsUsable && this.useReach) {
            this.verifyCaps(chunk, open);
            this.verifyReach(chunk, open & ~reach);
        }
    }

    /** No attempt that starts outside of the layers finds a type, and outside of those with many fish each pack has to pass a roll first. */
    public void verifyLayers(final LevelChunk chunk, final SpawnLayers layers) {
        final BlockPos pos = new BlockPos((chunk.locX << 4) + this.random.nextInt(56) - 20, this.level.getMinY() + this.random.nextInt(this.level.getHeight()), (chunk.locZ << 4) + this.random.nextInt(56) - 20);
        if (!this.level.isLoadedAndInBounds(pos)) {
            return;
        }
        final int section = (pos.getY() >> 4) - this.level.getMinSectionY();
        final Holder<Biome> biome = this.level.getBiome(pos);
        final boolean axolotls = !this.level.getChunkSource().getGenerator().getMobsAt(biome, this.level.structureManager(), MobCategory.AXOLOTLS, pos).isEmpty();
        final boolean fish = !this.level.getChunkSource().getGenerator().getMobsAt(biome, this.level.structureManager(), MobCategory.WATER_AMBIENT, pos).isEmpty();
        Verify.check("spawnlayers", (!axolotls || SpawnLayers.has(layers.axolotls(), section)) && (!fish || SpawnLayers.has(layers.fish(), section))
            && (!fish || biome.is(BiomeTags.REDUCED_WATER_AMBIENT_SPAWNS) || SpawnLayers.has(layers.manyFish(), section)), () -> biome + " at " + pos + " from " + chunk.getPos() + " " + layers);
    }

    public void verifyStarts(final TickTable rows, final int row, final LevelChunk chunk) {
        final SpawnStarts starts = chunk.weft$starts;
        for (final MobCategory category : this.categories) {
            final SpawnTables.Table table = this.tableOf(category);
            final SpawnLayers layers = rows.layers(row, category.ordinal());
            final long sections = layers == null ? -1L : category == MobCategory.AXOLOTLS ? layers.axolotls() : layers.fish();
            final long all = layers == null || category == MobCategory.AXOLOTLS ? -1L : layers.manyFish();
            double chance = 0.0;
            for (int column = 0; column < 256; ++column) {
                final int x = column & 15;
                final int z = column >> 4;
                final int top = chunk.weft$surface.getFirstAvailable(x, z);
                double found = 0.0;
                for (int y = this.level.getMinY(); y <= top; ++y) {
                    if (starts.isOpen(this.level, x, y, z, table == null ? Integer.MIN_VALUE : table.minY(), table == null ? Integer.MAX_VALUE : table.maxY(), -1L)) {
                        final int section = (y >> 4) - this.level.getMinSectionY();
                        found += !SpawnLayers.has(sections, section) ? 0.0 : SpawnLayers.has(all, section) ? 1.0 : SpawnWalk.ANY_FISH;
                    } else if (y > this.level.getMinY() && (table == null || y >= table.minY() && y <= table.maxY())) {
                        final BlockPos pos = new BlockPos(chunk.locX << 4 | x, y, chunk.locZ << 4 | z);
                        Verify.check("spawnstarts.solid", chunk.getBlockState(pos).isRedstoneConductor(chunk, pos), () -> pos + " " + chunk.getBlockState(pos));
                    }
                }
                chance += found / (256.0 * (top - this.level.getMinY() + 1));
            }
            final double counted = -Math.expm1(-rows.startRisk(row, category.ordinal()));
            final double expected = chance;
            Verify.check("spawnstarts.chance", Math.abs(expected - counted) < 1.0E-9, () -> category + " in " + chunk.getPos() + " " + counted + " instead of " + expected);
        }
    }

    private int reachable(final LevelChunk chunk) {
        return this.useReach ? this.reach.around(chunk) : -1;
    }

    private int reachableOf(final int open, final LevelChunk chunk) {
        final int reachable = open & this.reachable(chunk);
        if (Weft.VERIFY) {
            this.verifyReach(chunk, open & ~reachable);
        }
        return reachable;
    }

    private void verifyReach(final LevelChunk chunk, final int notReachable) {
        for (int left = notReachable; left != 0; left &= left - 1) {
            // the list of a random block in reach must be empty
            final MobCategory category = CATEGORIES[Integer.numberOfTrailingZeros(left)];
            final BlockPos pos = new BlockPos((chunk.locX << 4) + this.random.nextInt(56) - 20, this.level.getMinY() + this.random.nextInt(this.level.getHeight()), (chunk.locZ << 4) + this.random.nextInt(56) - 20);
            if (this.level.isLoadedAndInBounds(pos)) {
                Verify.check("spawnreach", this.level.getChunkSource().getGenerator().getMobsAt(this.level.getBiome(pos), this.level.structureManager(), category, pos).isEmpty(),
                    () -> category + " " + pos + " from " + chunk.getPos());
            }
        }
    }

    private int openCategories(final long marks) {
        return (marks & PlayerGrid.COUNTED) == 0L ? 0 : this.wanted & ~(int)(marks >>> PlayerGrid.FULL_SHIFT);
    }

    /** How many mobs the caps allow here, as in NaturalSpawner.spawnForChunk. */
    private int maxSpawns(final LevelChunk chunk, final MobCategory category) {
        final int limit = this.limit(category);
        int min = Integer.MAX_VALUE;
        final ReferenceList<ServerPlayer> players = this.level.moonrise$getNearbyPlayers().getPlayers(chunk.getPos(), NearbyPlayers.NearbyMapType.TICK_VIEW_DISTANCE);
        if (players != null) {
            for (final ServerPlayer player : players) {
                min = Math.min(limit - this.level.getChunkSource().chunkMap.getMobCountNear(player, category), min);
            }
        }
        return min == Integer.MAX_VALUE ? 0 : min;
    }

    private void attempt(final LevelChunk chunk, final MobCategory category, final long draw) {
        if (!START.on()) {
            final ChunkMap chunkMap = this.level.getChunkSource().chunkMap;
            NaturalSpawner.spawnCategoryForChunk(category, this.level, chunk, this.state::canSpawn, this.state::afterSpawn, this.maxSpawns(chunk, category), chunkMap::updatePlayerMobTypeMap);
            return;
        }

        final int x = startX(draw);
        final int z = startZ(draw);
        final int y = this.startY(chunk, draw);
        if (y < this.level.getMinY() + 1) {
            return;
        }

        final SpawnTables.Table table = this.tableOf(category);
        // the height never changes during an attempt
        if (table != null && (y < table.minY() || y > table.maxY())) {
            if (Weft.VERIFY) {
                this.verifyHeight(category, new BlockPos(chunk.locX << 4 | x, y, chunk.locZ << 4 | z));
            }
            return;
        }
        final BlockPos pos = new BlockPos(chunk.locX << 4 | x, y, chunk.locZ << 4 | z);
        // Paper ends the attempt if it starts in a block that conducts redstone. The position can be one above the world.
        final LevelChunkSection[] sections = chunk.getSections();
        final int section = (y >> 4) - this.level.getMinSectionY();
        if (section < sections.length && (sections[section].weft$solidQuarts() & CellMasks.bit(x, y & 15, z)) != 0L) {
            if (Weft.VERIFY) {
                Verify.check("spawnstart.solid", chunk.getBlockState(pos).isRedstoneConductor(chunk, pos), () -> pos + " " + chunk.getBlockState(pos));
            }
            return;
        }
        this.walkFrom(chunk, category, table, pos, 0, this.walk);
    }

    private static boolean hasAnyHeight(final SpawnTables.Table table) {
        return table.minY() == Integer.MIN_VALUE && table.maxY() == Integer.MAX_VALUE;
    }

    private static boolean canWalk(@Nullable final SpawnTables.Table table) {
        return SpawnWalk.SWITCH.on() && table != null && (table.places() & SpawnTables.ANYWHERE) == 0;
    }

    /**
     * The rest of an attempt that starts at this position.
     *
     * @param radius if it is not 0, a pack is known to get that far away from it, see {@link SpawnRange}
     */
    private void walkFrom(final LevelChunk chunk, final MobCategory category, @Nullable final SpawnTables.Table table, final BlockPos pos, final int radius, final SpawnWalk walk) {
        if (canWalk(table)) {
            if (Weft.VERIFY && !(walk instanceof SpawnTry)) {
                this.walkCheck.compare(chunk, category, table, pos, radius, this.state, () -> this.maxSpawns(chunk, category), this.random.nextLong());
            }
            walk.run(chunk, category, table, pos, SpawnWalk.ALL_PACKS, false, radius, radius > 0, this.state, () -> this.maxSpawns(chunk, category));
            return;
        }
        ChunkPreview.pauseReaders();
        NaturalSpawner.spawnCategoryForPosition(category, this.level, chunk, pos, this.state::canSpawn, this.state::afterSpawn, this.maxSpawns(chunk, category), this.level.getChunkSource().chunkMap::updatePlayerMobTypeMap);
    }

    private void verifyHeight(final MobCategory category, final BlockPos pos) {
        for (final MobSpawnSettings.SpawnerData data : this.level.getBiome(pos).value().getMobSettings().getMobs(category).unwrap()) {
            // the rules of these types draw nothing from the random generator
            Verify.check("spawnstart.height", !SpawnPlacements.checkSpawnRules(data.type, this.level, EntitySpawnReason.NATURAL, pos, this.random), () -> pos + " " + data);
        }
    }

    /** Whether a plugin sees the attempts that Paper gives up later than at the start block. */
    static boolean isObserved() {
        return PreCreatureSpawnEvent.getHandlerList().getRegisteredListeners().length != 0;
    }
}
