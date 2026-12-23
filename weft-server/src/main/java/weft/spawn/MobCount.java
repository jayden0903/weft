package weft.spawn;

import ca.spottedleaf.moonrise.common.list.EntityList;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.PotentialCalculator;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.chunk.LevelChunk;
import org.bukkit.event.entity.CreatureSpawnEvent;
import weft.Switch;
import weft.Verify;

/**
 * Counts the mobs of a level once per tick, like {@link NaturalSpawner#createState} with counts per player. It still looks at
 * every entity, so there is nothing to keep up to date. Paper goes from each mob to its chunk, the biome there and the
 * players around it, one cache miss after the other. Here the mobs are added up per chunk, and each player adds up the
 * chunks around him. The biome is only read for the few types that have a spawn cost in some biome.
 */
public final class MobCount {

    public static final Switch SWITCH = Switch.of("mobcount", true);

    private static final MobCategory[] CATEGORIES = MobCategory.values();

    // A count has 8 bits per category except MISC. Every second one can be added up over 256 chunks without a carry into the next.
    private static final int COUNT_BITS = 8;
    private static final long COUNT_MASK = (1L << COUNT_BITS) - 1L;
    private static final long EVEN_COUNTS = 0x00FF00FF00FF00FFL;

    private final ServerLevel level;
    private final ChunkCells cells = new ChunkCells();
    private Entity[] entities = new Entity[1024];
    private int[] chunkX = new int[1024];
    private int[] chunkZ = new int[1024];

    MobCount(final ServerLevel level) {
        this.level = level;
    }

    /** The mob counts of the players must be 0 before. */
    NaturalSpawner.SpawnState createState(final int spawnableChunks, final SpawnTables tables) {
        this.cells.clear();
        final PotentialCalculator potential = new PotentialCalculator();
        final int[] levelCounts = new int[CATEGORIES.length];
        this.countInCells(this.collect(), tables, potential, levelCounts);
        this.countInLevel(levelCounts);
        this.level.moonrise$getNearbyPlayers().weft$forEachPlayer(this::countForPlayer);

        final Object2IntOpenHashMap<MobCategory> map = new Object2IntOpenHashMap<>();
        for (final MobCategory category : CATEGORIES) {
            if (levelCounts[category.ordinal()] != 0) {
                map.put(category, levelCounts[category.ordinal()]);
            }
        }
        return new NaturalSpawner.SpawnState(spawnableChunks, map, potential, null);
    }

    /**
     * Writes the entities that may count to {@link #entities} and returns their number. This only reads fields of the entity, so
     * the processor can work on many of them at a time. The virtual call for the last condition would stop that.
     */
    private int collect() {
        final boolean all = this.level.paperConfig().entities.spawning.countAllMobsForSpawning;
        final EntityList list = this.level.moonrise$getEntityLookup().weft$accessibleEntities();
        final Entity[] raw = list.getRawData();
        final int size = list.size();
        if (this.entities.length < size) {
            this.entities = new Entity[size * 2];
            this.chunkX = new int[size * 2];
            this.chunkZ = new int[size * 2];
        }
        int found = 0;
        for (int i = 0; i < size; ++i) {
            final Entity entity = raw[i];
            if (entity.getType().getCategory() == MobCategory.MISC) {
                continue;
            }
            if (!all && entity.spawnReason != CreatureSpawnEvent.SpawnReason.NATURAL && entity.spawnReason != CreatureSpawnEvent.SpawnReason.CHUNK_GEN) {
                continue;
            }
            if (!(entity instanceof Mob mob && mob.isPersistenceRequired())) {
                this.entities[found++] = entity;
            }
        }
        return found;
    }

    private void countInCells(final int found, final SpawnTables tables, final PotentialCalculator potential, final int[] levelCounts) {
        for (int i = 0; i < found; ++i) { // on its own for the same reason
            final BlockPos pos = this.entities[i].blockPosition();
            this.chunkX[i] = pos.getX() >> 4;
            this.chunkZ[i] = pos.getZ() >> 4;
        }
        for (int i = 0; i < found; ++i) {
            final Entity entity = this.entities[i];
            this.entities[i] = null;
            if (entity instanceof Mob mob && mob.requiresCustomPersistence()) {
                continue;
            }
            final int chunkX = this.chunkX[i];
            final int chunkZ = this.chunkZ[i];
            if (tables.mayHaveSpawnCost(entity.getType())) {
                final BlockPos pos = entity.blockPosition();
                final LevelChunk chunk = this.level.weft$chunk(chunkX, chunkZ);
                final MobSpawnSettings.MobSpawnCost cost = chunk == null ? null : NaturalSpawner.getRoughBiome(pos, chunk).getMobSettings().getMobSpawnCost(entity.getType());
                if (cost != null) {
                    potential.addCharge(pos, cost.charge());
                }
            }

            final int cell = this.cells.cell(chunkX, chunkZ);
            final int category = entity.getType().getCategory().ordinal();
            final int shift = category * COUNT_BITS;
            if ((this.cells.value(cell) >>> shift & COUNT_MASK) != COUNT_MASK) {
                this.cells.set(cell, this.cells.value(cell) + (1L << shift));
            } else if (this.level.weft$chunk(chunkX, chunkZ) != null) { // more than the cell can count
                ++levelCounts[category];
                this.level.getChunkSource().chunkMap.updatePlayerMobTypeMap(entity);
            }
        }
    }

    private void countInLevel(final int[] levelCounts) {
        for (int i = 0; i < this.cells.size(); ++i) {
            final int cell = this.cells.usedCell(i);
            if (this.level.weft$chunk(this.cells.chunkX(cell), this.cells.chunkZ(cell)) == null) {
                this.cells.set(cell, 0L); // Paper only counts in full chunks
            } else {
                final long counts = this.cells.value(cell);
                addPairs(levelCounts, counts & EVEN_COUNTS, counts >>> COUNT_BITS & EVEN_COUNTS);
            }
        }
    }

    /** The player counts the mobs in the square in which he is in the chunks' TICK_VIEW_DISTANCE lists, as ChunkMap.updatePlayerMobTypeMap does. */
    private void countForPlayer(final ServerPlayer player, final int nearX, final int nearZ, final int nearRadius, final int countX, final int countZ, final int countRadius) {
        for (int chunkZ = countZ - countRadius; chunkZ <= countZ + countRadius; ++chunkZ) {
            long even = 0L;
            long odd = 0L;
            for (int chunkX = countX - countRadius; chunkX <= countX + countRadius; ++chunkX) {
                final long counts = this.cells.get(chunkX, chunkZ);
                even += counts & EVEN_COUNTS;
                odd += counts >>> COUNT_BITS & EVEN_COUNTS;
            }
            if ((even | odd) != 0L) {
                addPairs(player.mobCounts, even, odd);
            }
        }
    }

    /** Adds four numbers of 16 bits each to the categories 0, 2, 4, 6 and four to 1, 3, 5, 7. */
    private static void addPairs(final int[] target, final long even, final long odd) {
        for (int i = 0; i < 4; ++i) {
            target[2 * i] += (int)(even >>> 16 * i) & 0xFFFF;
            target[2 * i + 1] += (int)(odd >>> 16 * i) & 0xFFFF;
        }
    }

    /** Counts again with Paper's code. The player counts are the same afterwards if there is no difference. */
    void verify(final NaturalSpawner.SpawnState state, final NaturalSpawner.ChunkGetter chunks) {
        final int[][] counted = new int[this.level.players().size()][];
        for (int i = 0; i < counted.length; ++i) {
            final int[] counts = this.level.players().get(i).mobCounts;
            counted[i] = counts.clone();
            Arrays.fill(counts, 0);
        }
        final NaturalSpawner.SpawnState paper = NaturalSpawner.createState(state.getSpawnableChunkCount(), this.level.getAllEntities(), chunks, null, true);
        Verify.check("mobcount.level", state.getMobCategoryCounts().equals(paper.getMobCategoryCounts()),
            () -> state.getMobCategoryCounts() + ", Paper " + paper.getMobCategoryCounts());
        for (int i = 0; i < counted.length; ++i) {
            final int[] counts = counted[i];
            final ServerPlayer player = this.level.players().get(i);
            Verify.check("mobcount.player", Arrays.equals(counts, player.mobCounts),
                () -> player.getScoreboardName() + " " + Arrays.toString(counts) + ", Paper " + Arrays.toString(player.mobCounts));
        }
        // the sums of the same charges in the same order are the same bit for bit
        for (int y = -1000; y <= 1000; y += 500) {
            final BlockPos pos = new BlockPos(y / 3, y, -y);
            final double energy = state.weft$potential().getPotentialEnergyChange(pos, 1.0);
            final double paperEnergy = paper.weft$potential().getPotentialEnergyChange(pos, 1.0);
            Verify.check("mobcount.charge", energy == paperEnergy, () -> pos + " " + energy + ", Paper " + paperEnergy);
        }
    }
}
