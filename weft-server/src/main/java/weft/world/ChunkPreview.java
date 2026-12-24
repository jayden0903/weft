package weft.world;

import ca.spottedleaf.moonrise.common.util.SimpleThreadUnsafeRandom;
import java.util.Arrays;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import weft.MainEpoch;
import weft.Timings;
import weft.Verify;
import weft.Weft;
import weft.area.Crew;
import weft.engine.AheadLoop;
import weft.engine.Feature;
import weft.engine.WeftEngine;
import weft.net.TrackerPass;
import weft.spawn.SpawnLoop;
import weft.spawn.SpawnTry;

/**
 * Draws the random ticks and spawn attempts of a tick and tries them out on all threads of the engine, a few rows of the {@link TickTable} ahead
 * of the main thread. Of some 650 only about 30 write a block, call an event or spawn a mob. The main thread does those as always, in the same
 * order, and passes over the others without touching their chunks.
 *
 * <p>Each has its own random seed, so it gives the same result as long as the world is the same. During the loop it changes in three ways:</p>
 * <ul>
 * <li>Somebody writes a block. {@link LevelChunk} reports it, and the main thread does everything itself that has looked at that chunk, with the same seed.</li>
 * <li>Plugin code runs, or a chunk is loaded ({@link MainEpoch#foreign}). Then nothing is known any more, and the rows that are left are drawn again.</li>
 * <li>A mob spawns. That closes categories, which the main thread looks at itself, and changes nothing that an attempt without a result has read.</li>
 * </ul>
 * A block that grows below an entity moves it, and an attempt asks where the players are. That counts as plugin code, see {@link #entityMoves}.
 * Before any of that happens the workers stop reading, see {@link #pauseReaders}.
 */
public final class ChunkPreview extends AheadLoop implements RowTries.Quiet {

    public static final Feature FEATURE = Feature.of("chunkpreview");

    /** The answer of a try: the main thread has to do it. */
    static final byte MAYBE = 0;

    /** Nothing happens, and all blocks that were read are at most so many chunks away. */
    private static byte nothingWithin(final int chunks) {
        return (byte)(chunks + 1);
    }

    /** Instead of a roll or a category: the chances of the row are not known, so it draws at its turn. */
    private static final int ALL = -1;
    private static final int ROWS = 64; // of one item of the loop, about 15 us
    // The main thread has nothing to do until the first item is done, so the first ones are smaller.
    private static final int SMALL_ITEMS = 8;
    private static final int SMALL_ROWS = 16;
    private static final int MIN_ROWS = 1024; // with fewer it is not worth to wake the workers
    private static final int MIN_ROWS_LEFT = 128;
    private static final int MOST_STARTS = 16; // of the loop per tick
    private static final int MOST_CHUNKS_AWAY = 31; // see wasWritten

    /** The one whose loop runs now. */
    @Nullable
    private static ChunkPreview running;

    private final ServerLevel level;
    private final TickTable table;
    private final RandomTicks randomTicks;
    private final Helper[] helpers;
    private final SimpleThreadUnsafeRandom seeded = new SimpleThreadUnsafeRandom(0L); // of a tick on the main thread

    // Of one start of the loop. The workers read it.
    private Part[] parts = new Part[0];
    private int first; // row of the first part
    @Nullable
    private SpawnLoop spawning; // null if the attempts are not drawn ahead
    private boolean spawnsEndLoop; // plugin code ran at the last spawn

    // main thread
    private int epoch;
    private final RowChanges tickChanges = new RowChanges();
    private final RowChanges startChanges = new RowChanges();
    private final long[] written = new long[64]; // a bit per chunk, other chunks at a distance of 64 share it
    private boolean anyWritten;

    private volatile long touched;

    /** The random ticks and spawn attempts of the rows of an item. */
    private static final class Part {
        final RowTries ticks = new RowTries();
        final RowTries attempts = new RowTries();
    }

    /** What each thread has for itself. */
    private static final class Helper {
        final SimpleThreadUnsafeRandom random;
        final Hazard ticks;
        final Hazard starts;
        final SimpleThreadUnsafeRandom seeded = new SimpleThreadUnsafeRandom(0L);
        final SpawnTry walk;

        Helper(final ServerLevel level) {
            this.random = new SimpleThreadUnsafeRandom(level.random.nextLong());
            this.ticks = new Hazard(this.random);
            this.starts = new Hazard(this.random);
            this.walk = new SpawnTry(level);
        }
    }

    ChunkPreview(final ServerLevel level, final TickTable table, final RandomTicks randomTicks) {
        super(FEATURE);
        this.level = level;
        this.table = table;
        this.randomTicks = randomTicks;
        this.helpers = new Helper[Math.max(0, Crew.THREADS) + 1]; // parallelism() can grow later, see Crew.use
        Arrays.setAll(this.helpers, slot -> new Helper(level));
    }

    /** Whether it is worth it in this tick. */
    static boolean isUsable(final ServerLevel level, final TickTable table) {
        return FEATURE.on() && !weft.state.Shared.isShared() && table.size() >= MIN_ROWS && Crew.parallelism() > 1 && level.getSectionsCount() <= Long.SIZE
            && !level.captureTreeGeneration && !level.captureBlockStates;
    }

    // ---- main thread: the loop

    /**
     * Everything that happens in the rows, one after the other.
     *
     * @return the first row that is not done, or the size
     */
    int visit(@Nullable final SpawnLoop spawning) {
        final int size = this.table.size();
        TrackerPass.finish("the preview of the chunks"); // which needs the threads
        running = this;
        int row = 0;
        for (int i = 0; i < MOST_STARTS && size - row >= MIN_ROWS_LEFT && this.open(row, spawning); ++i) {
            row = this.visitFrom(row, spawning);
            this.end();
        }
        this.close();
        return row;
    }

    /** Also after an exception. */
    void close() {
        this.end();
        running = null;
        this.spawning = null;
    }

    private boolean open(final int first, @Nullable final SpawnLoop spawning) {
        final int parts = itemOf(this.table.size() - first - 1) + 1;
        if (parts > this.parts.length) {
            final int known = this.parts.length;
            this.parts = Arrays.copyOf(this.parts, parts);
            for (int i = known; i < parts; ++i) {
                this.parts[i] = new Part();
            }
        }
        this.first = first;
        this.spawning = spawning != null && spawning.mayTryAhead() ? spawning : null;
        this.epoch = MainEpoch.foreign();
        this.tickChanges.clear();
        this.startChanges.clear();
        this.anyWritten = false;
        Arrays.fill(this.written, 0L);
        return this.start(parts);
    }

    /** The number of the first row of an item, counted from the first one of the loop. */
    private static int firstRowOf(final int item) {
        return item < SMALL_ITEMS ? item * SMALL_ROWS : SMALL_ITEMS * SMALL_ROWS + (item - SMALL_ITEMS) * ROWS;
    }

    private static int itemOf(final int row) {
        return row < SMALL_ITEMS * SMALL_ROWS ? row / SMALL_ROWS : SMALL_ITEMS + (row - SMALL_ITEMS * SMALL_ROWS) / ROWS;
    }

    /** @return the first row that is not done */
    private int visitFrom(final int first, @Nullable final SpawnLoop spawning) {
        final int size = this.table.size();
        for (int row = first; row < size; ++row) {
            final int item = itemOf(row - first);
            if (!this.await(item)) {
                return row;
            }
            final Part part = this.parts[item];
            final int from = row;
            final int end = Math.min(size, first + firstRowOf(item + 1));
            row = this.tickChanges.next(from, part.ticks.nextLoud(from, end, this));
            if (this.spawning != null) {
                row = this.startChanges.next(from, part.attempts.nextLoud(from, row, this));
            } else if (spawning != null) {
                row = this.table.nextStart(spawning.hazard(), from, row);
            }
            if (Weft.VERIFY) {
                this.verifyQuiet(part, from, row);
            }
            if (row == end && end != size) {
                this.table.arrive(from, --row, spawning);
                continue;
            }
            this.table.arrive(from, row, spawning);
            if (row == size) {
                break;
            }
            final LevelChunk chunk = this.table.chunk(row);
            if (spawning != null) {
                final long time = Timings.startDetail();
                this.spawn(part.attempts, row, chunk, spawning);
                Timings.endDetail(Timings.Phase.SPAWN, time);
            }
            this.tick(part.ticks, row, chunk);
            if (this.table.learnChanges(spawning) || !this.isCurrent()) {
                return row + 1;
            }
            this.resume();
        }
        return size;
    }

    /** Whether no plugin code ran and no chunk was loaded since the loop started. */
    private boolean isCurrent() {
        return this.epoch == MainEpoch.foreign();
    }

    @Override
    public boolean isQuiet(final int row, final byte answer) {
        return answer != MAYBE && this.isCurrent() && !(this.anyWritten && this.wasWritten(row, answer - 1));
    }

    /** The random ticks of a chunk. */
    private void tick(final RowTries ticks, final int row, final LevelChunk chunk) {
        final int speed = this.table.speed();
        final double thunder = this.table.thunder();
        final double ice = this.table.iceRisk(row);
        final int first = ticks.begin(row);
        if (this.tickChanges.begin(row) || first < ticks.size && ticks.rows[first] == row && ticks.kinds[first] == ALL) {
            this.table.countIfUnknown(row);
            if (!this.randomTicks.hazard().passes(this.table.tickRisks()[row])) {
                this.randomTicks.walk(chunk, speed, thunder, ice, 0);
            }
            return;
        }
        for (int i = first; i < ticks.size && ticks.rows[i] == row; ++i) {
            if (this.isQuiet(row, ticks.answers[i])) {
                if (Weft.VERIFY) {
                    this.verifyTick(ticks, i);
                }
                continue;
            }
            final int roll = ticks.kinds[i];
            if (roll > speed) {
                final int section = TickPlan.sectionOf(roll, speed);
                final LevelChunkSection blocks = chunk.getSections()[section];
                final int place = this.randomTicks.draw(blocks, ticks.seeds[i], this.seeded);
                if (Weft.VERIFY) {
                    TickPlan.verify(this.table, row, chunk, section, place);
                }
                if (place != TickPlan.NONE) {
                    this.randomTicks.tickBlock(chunk, section, blocks, (short)place, this.seeded);
                }
            } else if (roll == 0) {
                this.randomTicks.strike(chunk);
            } else {
                this.seeded.setSeed(ticks.seeds[i]);
                pauseReaders();
                this.randomTicks.freeze(chunk, this.seeded);
            }
            if (this.tickChanges.duringTurn()) {
                this.randomTicks.walk(chunk, speed, thunder, ice, roll + 1);
                return;
            }
        }
    }

    /** The spawn attempts of a chunk. */
    private void spawn(final RowTries attempts, final int row, final LevelChunk chunk, final SpawnLoop spawning) {
        if (this.spawning == null || this.startChanges.begin(row)) {
            if (!spawning.hazard().passes(this.table.startRisk(row))) {
                spawning.spawn(this.table, row, chunk);
            }
            return;
        }
        for (int i = attempts.begin(row); i < attempts.size && attempts.rows[i] == row; ++i) {
            final int category = attempts.kinds[i];
            if (category == ALL) {
                spawning.spawn(this.table, row, chunk);
                return;
            }
            if (this.isQuiet(row, attempts.answers[i])) {
                if (Weft.VERIFY) {
                    this.verifyAttempt(attempts, i);
                }
                continue;
            }
            spawning.refreshIfNeeded();
            if ((this.table.open(row) >> category & 1) == 0) {
                continue;
            }
            final int before = MainEpoch.now();
            spawning.attempt(this.table, row, category, attempts.seeds[i]);
            if (before != MainEpoch.now()) {
                this.spawnsEndLoop = !this.isCurrent();
            }
            if (this.startChanges.duringTurn() || !this.isCurrent()) {
                spawning.spawn(this.table, row, chunk, category + 1); // the attempts that are left are thrown away
                return;
            }
        }
    }

    // ---- main thread: what changes meanwhile

    /** Before the main thread changes anything in the world that a random tick or a spawn attempt may read, or lets other code do it. Until the end of the turn. */
    public static void pauseReaders() {
        final ChunkPreview preview = running;
        if (preview != null && Crew.isOwner()) {
            preview.pause();
        }
    }

    /** Before the server moves an entity in the middle of the loop. */
    public static void entityMoves() {
        if (running != null && Crew.isOwner()) {
            pauseReaders();
            MainEpoch.changed();
        }
    }

    /** Before a block of the chunk changes. */
    public static void written(final LevelChunk chunk) {
        final ChunkPreview preview = running;
        if (preview != null && Crew.isOwner() && preview.level == chunk.level) {
            preview.pause();
            preview.anyWritten = true;
            preview.written[chunk.locZ & 63] |= 1L << chunk.locX;
        }
    }

    /** @param distance at most {@link #MOST_CHUNKS_AWAY}, a square of 64 chunks has all bits */
    private boolean wasWritten(final int row, final int distance) {
        final long square = (1L << 2 * distance + 1) - 1L;
        final long columns = Long.rotateLeft(square, this.table.chunkX(row) - distance);
        final int z = this.table.chunkZ(row);
        for (int i = -distance; i <= distance; ++i) {
            if ((this.written[z + i & 63] & columns) != 0L) {
                return true;
            }
        }
        return false;
    }

    /** The chances of the random ticks of a row changed. */
    void ticksChanged(final int row) {
        this.tickChanges.add(row);
    }

    /** The chances of the spawn attempts of a row changed. */
    void startsChanged(final int row) {
        this.startChanges.add(row);
    }

    // ---- all threads

    @Override
    protected void run(final int item, final int slot) {
        final Helper helper = this.helpers[slot];
        final RowTries ticks = this.parts[item].ticks;
        final RowTries attempts = this.parts[item].attempts;
        final int from = this.first + firstRowOf(item);
        final int to = Math.min(this.first + firstRowOf(item + 1), this.table.size());

        this.drawTicks(ticks, from, to, helper);
        attempts.clear();
        if (this.spawning != null) {
            this.drawAttempts(attempts, from, to, helper);
        }
        // the next checks make the main thread wait for this one, so they come as often as a tick or an attempt takes
        if (!this.mayGoOn(slot)) {
            return;
        }
        if (!this.fetch(ticks, attempts, helper, slot)) {
            return;
        }
        for (int i = 0; i < attempts.size; ++i) {
            if (!this.mayGoOn(slot)) {
                return;
            }
            final int category = attempts.kinds[i];
            if (category != ALL) {
                final int reach = this.spawning.tryAttempt(this.table, attempts.rows[i], category, attempts.seeds[i], helper.walk);
                attempts.answers[i] = reach < 0 || reach > MOST_CHUNKS_AWAY ? MAYBE : nothingWithin(reach);
                if (reach < 0 && this.spawnsEndLoop) {
                    this.expectEndAt(item);
                }
            }
        }
        for (int i = 0; i < ticks.size; ++i) {
            if (!this.mayGoOn(slot)) {
                return;
            }
            if (this.doesNothing(ticks, i, helper.seeded)) {
                ticks.answers[i] = nothingWithin(RandomTicks.REACH);
            }
        }
    }

    private boolean doesNothing(final RowTries ticks, final int index, final RandomSource random) {
        final int roll = ticks.kinds[index];
        if (roll <= 0) { // lightning, or the row is not counted
            return false;
        }
        final LevelChunk chunk = this.table.chunk(ticks.rows[index]);
        final int section = TickPlan.sectionOf(roll, this.table.speed());
        return section == TickPlan.NONE ? this.randomTicks.freezesNothing(chunk, ticks.seeds[index], random)
            : this.randomTicks.doesNothing(chunk, section, ticks.seeds[index], random);
    }

    private void drawTicks(final RowTries ticks, final int from, final int to, final Helper helper) {
        ticks.clear();
        final double[] risks = this.table.tickRisks();
        for (int row = helper.ticks.passAll(risks, from, to); row < to; row = helper.ticks.passAll(risks, row + 1, to)) {
            if (this.table.isCounted(row)) {
                TickPlan.drawRow(this.table, row, helper.ticks, ticks);
            } else {
                ticks.add(row, ALL);
            }
        }
        for (int i = 0; i < ticks.size; ++i) {
            ticks.seeds[i] = helper.random.nextLong();
        }
    }

    private void drawAttempts(final RowTries attempts, final int from, final int to, final Helper helper) {
        for (int row = this.table.nextStart(helper.starts, from, to); row < to; row = this.table.nextStart(helper.starts, row + 1, to)) {
            if (!this.table.areStartsKnown(row)) {
                attempts.add(row, ALL);
                continue;
            }
            for (int left = this.table.open(row); left != 0; left &= left - 1) {
                final int category = Integer.numberOfTrailingZeros(left);
                if (helper.starts.hits(this.table.startRisk(row, category))) {
                    attempts.add(row, category);
                }
            }
        }
        for (int i = 0; i < attempts.size; ++i) {
            attempts.seeds[i] = helper.random.nextLong();
        }
    }

    /**
     * Reads what the tries will read, one kind of object after the other. No branch depends on what is read, so the processor waits for all
     * of them at once. Nothing is kept, so it does not matter if something changes meanwhile.
     *
     * @return false if the loop is over
     */
    private boolean fetch(final RowTries ticks, final RowTries attempts, final Helper helper, final int slot) {
        final int count = ticks.size;
        final LevelChunk[] chunks = new LevelChunk[count];
        final LevelChunkSection[] sections = new LevelChunkSection[count];
        final int[] places = new int[count];
        long touched = 0L;
        for (int i = 0; i < count; ++i) {
            chunks[i] = this.table.chunk(ticks.rows[i]);
            touched += chunks[i].locX;
        }
        for (int i = 0; i < attempts.size; ++i) {
            touched += this.table.chunk(attempts.rows[i]).locX;
        }
        if (!this.mayGoOn(slot)) {
            return false;
        }
        for (int i = 0; i < count; ++i) {
            sections[i] = chunks[i].getSections()[Math.max(TickPlan.sectionOf(ticks.kinds[i], this.table.speed()), 0)];
            touched += sections[i].weft$ticks();
        }
        for (int i = 0; i < attempts.size; ++i) {
            touched += this.spawning.fetch(this.table.chunk(attempts.rows[i]), attempts.seeds[i], helper.seeded);
        }
        if (!this.mayGoOn(slot)) {
            return false;
        }
        for (int i = 0; i < count; ++i) {
            places[i] = Math.max(this.randomTicks.draw(sections[i], ticks.seeds[i], helper.seeded), 0);
            touched += sections[i].states.data.storage().getSize();
        }
        if (!this.mayGoOn(slot)) {
            return false;
        }
        for (int i = 0; i < count; ++i) {
            touched += sections[i].states.get(places[i]).isRandomlyTicking() ? 1 : 0;
            touched += chunks[i].starlight$getSkyNibbles().length;
        }
        if (touched == Long.MIN_VALUE) { // keeps the compiler from removing the reads
            this.touched = touched;
        }
        return this.mayGoOn(slot);
    }

    // ---- verify mode: at the turn of the entries that are passed over

    private void verifyQuiet(final Part part, final int from, final int to) {
        for (int i = part.ticks.begin(from); i < part.ticks.size && part.ticks.rows[i] < to; ++i) {
            this.verifyTick(part.ticks, i);
        }
        for (int i = part.attempts.begin(from); i < part.attempts.size && part.attempts.rows[i] < to; ++i) {
            this.verifyAttempt(part.attempts, i);
        }
    }

    private void verifyTick(final RowTries ticks, final int index) {
        final int row = ticks.rows[index];
        final LevelChunk chunk = this.table.chunk(row);
        final int section = TickPlan.sectionOf(ticks.kinds[index], this.table.speed());
        this.randomTicks.countSuccess();
        if (section != TickPlan.NONE) {
            TickPlan.verify(this.table, row, chunk, section, this.randomTicks.draw(chunk.getSections()[section], ticks.seeds[index], this.seeded));
        }
        Verify.check(section == TickPlan.NONE ? "chunkpreview.ice" : "chunkpreview.tick", WeftEngine.dryRun(() -> this.randomTicks.triesNothing(chunk, section, ticks.seeds[index], this.seeded)), () -> chunk.getPos() + " section " + section);
    }

    private void verifyAttempt(final RowTries attempts, final int index) {
        final int row = attempts.rows[index];
        final int category = attempts.kinds[index];
        if ((this.table.open(row) >> category & 1) != 0) {
            Verify.check("chunkpreview.spawn", WeftEngine.dryRun(() -> this.spawning.tryAttempt(this.table, row, category, attempts.seeds[index], this.helpers[0].walk) >= 0),
                () -> this.table.chunk(row).getPos() + " category " + category);
        }
    }
}
