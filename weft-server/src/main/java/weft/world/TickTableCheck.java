package weft.world;

import ca.spottedleaf.moonrise.common.list.ReferenceList;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import java.util.function.Predicate;
import java.util.random.RandomGenerator;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import weft.Verify;
import weft.spawn.SpawnLoop;

/** The verify mode of the {@link TickTable}: asks for every row what Paper's loop would ask, and makes the numbers of the row again. */
final class TickTableCheck {

    private final TickTable table;
    private final ServerLevel level;
    private final RandomTicks randomTicks;
    private final RandomGenerator random = new java.util.SplittableRandom(1L);
    /** By chunk key, what getInhabitedTime gave at the chunk's last turn. */
    private Long2LongOpenHashMap inhabited = new Long2LongOpenHashMap();
    private Long2LongOpenHashMap inhabitedNow = new Long2LongOpenHashMap();
    /** The tick of the last look. */
    private int looked;

    TickTableCheck(final TickTable table, final ServerLevel level, final RandomTicks randomTicks) {
        this.table = table;
        this.level = level;
        this.randomTicks = randomTicks;
    }

    /** At the start of a tick: the rows are the chunks of the list, and the same ones tick. */
    void checkRows(final Predicate<LevelChunk> paper) {
        if (++this.looked != MinecraftServer.currentTick) { // the level was divided meanwhile, and the tables of its areas added the time
            this.leaveOut();
            this.looked = MinecraftServer.currentTick;
        }
        final ReferenceList<ServerChunkCache.ChunkAndHolder> list = this.level.moonrise$getPlayerTickingChunks();
        Verify.check("ticktable.size", list.size() == this.table.size(), () -> this.table.size() + " instead of " + list.size());
        for (int row = 0; row < this.table.size(); ++row) {
            final int index = row;
            final LevelChunk chunk = this.table.chunk(row);
            Verify.check("ticktable.rows", chunk.weft$row == index && list.contains(chunk.moonrise$getChunkAndHolder()), () -> chunk.getPos().toString());
            Verify.check("ticktable.near", this.table.ticks(row) == paper.test(chunk), () -> chunk.getPos().toString());
        }
        final Long2LongOpenHashMap last = this.inhabited;
        this.inhabited = this.inhabitedNow;
        this.inhabitedNow = last;
        this.inhabitedNow.clear();
    }

    /** Paper's loop adds the inhabited time from now on. */
    void leaveOut() {
        this.inhabited.clear();
        this.inhabitedNow.clear();
    }

    /** The table passes over the rows from..to - 1, and row {@code to} is next. */
    void checkQuiet(final int from, final int to, @Nullable final SpawnLoop spawning) {
        for (int row = from; row <= Math.min(to, this.table.size() - 1); ++row) {
            final LevelChunk chunk = this.table.chunk(row);
            if (spawning != null) {
                Verify.check("ticktable.spawns", this.table.mayStart(row) == (this.table.ticks(row) && this.level.getChunkSource().chunkMap.anyPlayerCloseEnoughForSpawning(chunk.getPos(), true)), () -> chunk.getPos().toString());
                if (this.table.mayStart(row)) {
                    spawning.verify(chunk, this.table.openAnywhere(row), this.table.open(row));
                    spawning.verifyLayers(chunk, this.table.layersOf(row));
                }
            }
            if (this.table.ticks(row)) {
                this.checkRisks(row, chunk, spawning);
            }
        }
    }

    private void checkRisks(final int row, final LevelChunk chunk, @Nullable final SpawnLoop spawning) {
        this.randomTicks.verifyRate(chunk, this.table.speed(), this.table.iceRisk(row));
        final double tickRisk = this.table.tickRisk(row);
        if (tickRisk != Double.POSITIVE_INFINITY) {
            LiveTicks.verify(this.level, chunk, this.random);
            chunk.weft$countRandomTicks();
            Verify.check("ticktable.ticks", tickRisk == this.table.tickRisk(row), () -> "missed a change in " + chunk.getPos());
            if (this.table.iceRisk(row) == 0.0 && this.table.speed() > 0) {
                final BlockPos above = this.level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, new BlockPos(chunk.locX << 4 | this.random.nextInt(16), 0, chunk.locZ << 4 | this.random.nextInt(16)));
                Verify.check("ticktable.ice", this.level.paperConfig().environment.disableIceAndSnow || !this.level.isRaining() && !this.level.getBiome(above).value().shouldFreeze(this.level, above.below()), () -> "froze at " + above);
            }
        }
        if (spawning != null && this.table.areStartsKnown(row) && this.table.mayStart(row) && this.random.nextInt(200) == 0) {
            spawning.verifyStarts(this.table, row, chunk);
        }
    }

    /** At the turn of the chunk. */
    void checkInhabited(final int from, final int to, final long passing) {
        for (int row = from; row <= Math.min(to, this.table.size() - 1); ++row) {
            final LevelChunk chunk = this.table.chunk(row);
            final long key = chunk.getPos().toLong();
            final long time = chunk.getInhabitedTime();
            if (this.inhabited.containsKey(key)) {
                final long expected = this.inhabited.get(key) + (this.table.ticks(row) ? passing : 0L);
                Verify.check("ticktable.inhabited", time == expected, () -> chunk.getPos() + " " + time + " instead of " + expected);
            }
            this.inhabitedNow.put(key, time);
        }
    }

    /** Before the ticking blocks of a chunk are counted without a report. */
    void checkReports(final LevelChunk chunk) {
        if (!chunk.weft$randomTicksChanged) {
            final double known = chunk.weft$randomTickHazard;
            final long sections = chunk.weft$randomTickSections;
            chunk.weft$countRandomTicks();
            Verify.check("random_tick_count", known == chunk.weft$randomTickHazard && sections == chunk.weft$randomTickSections, () -> "missed a change in " + chunk.getPos());
        }
    }
}
