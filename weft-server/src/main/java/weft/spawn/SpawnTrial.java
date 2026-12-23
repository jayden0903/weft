package weft.spawn;

import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.PotentialCalculator;
import net.minecraft.world.level.chunk.LevelChunk;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.slf4j.Logger;
import weft.world.TickTable;

/**
 * A test, not a feature: {@code -Dweft.spawntrial=20000} compares what Paper's spawner and {@link SpawnLoop} spawn. In every
 * tick both make a few whole rounds over all chunks, in turn, in the same world and with empty mob caps. The mobs are
 * real and are removed after each round. The end result is one line per statistic with a p value: if both spawn with the
 * same probabilities, it is spread evenly between 0 and 1, and a value below 0.001 means a difference.
 *
 * <p>A cell of a statistic must count independent events. Everything that one attempt spawns has the same height and is close
 * together, so for the place only the first mob of each category counts per visit to a chunk. For the types and the
 * sizes the unit is a group, the mobs of one type from one visit.</p>
 */
final class SpawnTrial {

    static final int ROUNDS = Integer.getInteger("weft.spawntrial", 0);

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int ROUNDS_PER_TICK = 10;
    private static final int PAPER = 0;
    private static final int WEFT = 1;
    private static final List<MobCategory> CATEGORIES = List.of(NaturalSpawner.SPAWNING_CATEGORIES);

    private final ServerLevel level;
    private final SpawnLoop loop;
    private int rounds;

    // statistic -> cell -> groups of Paper and Weft
    private final Map<String, Map<String, int[]>> statistics = new TreeMap<>();

    SpawnTrial(final ServerLevel level, final SpawnLoop loop) {
        this.level = level;
        this.loop = loop;
    }

    /** Before the chunk loop of a tick, with the player events of the tick already called. */
    void tick(final List<LevelChunk> chunks) {
        this.tick(chunks, null);
    }

    void tick(final TickTable table) {
        this.tick(table.tickingChunks(), table);
    }

    private void tick(final List<LevelChunk> chunks, @Nullable final TickTable table) {
        final int[][] counts = new int[this.level.players().size()][];
        for (int i = 0; i < counts.length; ++i) {
            counts[i] = this.level.players().get(i).mobCounts.clone();
        }
        for (int i = 0; i < ROUNDS_PER_TICK && this.rounds < ROUNDS; ++i, ++this.rounds) {
            final int first = this.rounds & 1;
            this.round(first, chunks, table);
            this.round(1 - first, chunks, table);
            if (this.rounds + 1 == ROUNDS || (this.rounds + 1) % 2000 == 0) {
                this.report(this.rounds + 1);
            }
        }
        for (int i = 0; i < counts.length; ++i) {
            System.arraycopy(counts[i], 0, this.level.players().get(i).mobCounts, 0, counts[i].length);
        }
    }

    private void round(final int side, final List<LevelChunk> chunks, @Nullable final TickTable table) {
        for (final ServerPlayer player : this.level.players()) {
            Arrays.fill(player.mobCounts, 0);
            Arrays.fill(player.mobBackoffCounts, 0);
        }
        final NaturalSpawner.SpawnState state = new NaturalSpawner.SpawnState(0, new Object2IntOpenHashMap<>(), new PotentialCalculator(), null);
        final var entities = this.level.moonrise$getEntityLookup().weft$accessibleEntities();
        final List<Entity> spawned = new ArrayList<>();
        if (side == WEFT && table != null) {
            this.loop.begin(state, CATEGORIES, table);
            final int[] before = {entities.size()};
            table.visitSpawns(this.loop, chunk -> {
                if (entities.size() > before[0]) {
                    final List<Entity> visit = new ArrayList<>(Arrays.asList(entities.getRawData()).subList(before[0], entities.size()));
                    this.record(side, visit);
                    spawned.addAll(visit);
                    before[0] = entities.size();
                }
            });
            spawned.forEach(entity -> entity.discard(EntityRemoveEvent.Cause.PLUGIN));
            return;
        }
        if (side == WEFT) {
            this.loop.begin(state, CATEGORIES, chunks);
        }
        for (final LevelChunk chunk : chunks) {
            final int before = entities.size();
            if (side == WEFT) {
                this.loop.spawn(chunk);
            } else if (this.level.getWorldBorder().isWithinBounds(chunk.getPos()) && this.level.getChunkSource().chunkMap.anyPlayerCloseEnoughForSpawning(chunk.getPos(), true)) {
                NaturalSpawner.spawnForChunk(this.level, chunk, state, CATEGORIES);
            }
            if (entities.size() > before) {
                final List<Entity> visit = new ArrayList<>(Arrays.asList(entities.getRawData()).subList(before, entities.size()));
                this.record(side, visit);
                spawned.addAll(visit);
            }
        }
        for (final Entity entity : spawned) {
            entity.discard(EntityRemoveEvent.Cause.PLUGIN);
        }
    }

    private void record(final int side, final List<Entity> visit) {
        final Map<EntityType<?>, List<Entity>> groups = new LinkedHashMap<>();
        for (final Entity entity : visit) {
            groups.computeIfAbsent(entity.getType(), type -> new ArrayList<>()).add(entity);
        }
        groups.forEach((type, group) -> {
            this.add(side, "type", EntityType.getKey(type).getPath());
            this.add(side, "group size", EntityType.getKey(type).getPath() + " " + group.size());
        });
        final Set<MobCategory> seen = EnumSet.noneOf(MobCategory.class);
        for (final Entity mob : visit) {
            if (!seen.add(mob.getType().getCategory())) {
                continue;
            }
            final String category = mob.getType().getCategory().getName();
            final Player player = this.level.getNearestPlayer(mob, -1.0);
            this.add(side, "height " + category, String.format(Locale.ROOT, "%4d", Math.floorDiv(mob.getBlockY(), 8) * 8));
            this.add(side, "distance " + category, String.format(Locale.ROOT, "%3d", (int)(mob.distanceTo(player) / 8.0F) * 8));
            this.add(side, "place in chunk " + category, (mob.getBlockX() >> 2 & 3) + " " + (mob.getBlockZ() >> 2 & 3));
        }
    }

    private void add(final int side, final String statistic, final String cell) {
        ++this.statistics.computeIfAbsent(statistic, key -> new TreeMap<>()).computeIfAbsent(cell, key -> new int[2])[side];
    }

    /**
     * Each cell counts rare independent events, so with equal probabilities (a - b)^2 / (a + b) has a chi-square distribution
     * with one degree of freedom, and the sum over all cells one per cell. This also finds a difference in the total.
     */
    private void report(final int rounds) {
        this.statistics.forEach((statistic, cells) -> {
            double sum = 0.0;
            int freedom = 0;
            final int[] rest = new int[2]; // cells that are too small on their own
            final int[] total = new int[2];
            for (final int[] cell : cells.values()) {
                total[PAPER] += cell[PAPER];
                total[WEFT] += cell[WEFT];
                if (cell[PAPER] + cell[WEFT] < 20) {
                    rest[PAPER] += cell[PAPER];
                    rest[WEFT] += cell[WEFT];
                } else {
                    sum += deviation(cell);
                    ++freedom;
                }
            }
            if (rest[PAPER] + rest[WEFT] >= 20) {
                sum += deviation(rest);
                ++freedom;
            }
            if (freedom == 0) {
                return;
            }
            LOGGER.info("[weft-spawntrial] {}", String.format(Locale.ROOT, "%d rounds, %-36s Paper %6d  Weft %6d  chi2 %7.1f / %2d  p %.4f",
                rounds, statistic, total[PAPER], total[WEFT], sum, freedom, probabilityAbove(sum, freedom)));
        });
        if (rounds == ROUNDS) {
            this.statistics.forEach((statistic, cells) -> {
                final StringBuilder out = new StringBuilder(statistic).append(':');
                cells.forEach((cell, count) -> out.append(' ').append(cell.trim()).append('=').append(count[PAPER]).append('/').append(count[WEFT]).append(','));
                LOGGER.info("[weft-spawntrial] {}", out);
            });
            LOGGER.info("[weft-spawntrial] done");
        }
    }

    private static double deviation(final int[] cell) {
        final double difference = cell[PAPER] - cell[WEFT];
        return difference * difference / (cell[PAPER] + cell[WEFT]);
    }

    /** The upper tail of the chi-square distribution, by its recurrence in steps of two degrees of freedom. */
    private static double probabilityAbove(final double value, final int freedom) {
        final double x = value / 2.0;
        double term; // x^(k/2) e^-x / gamma(k/2 + 1)
        double tail;
        int k;
        if ((freedom & 1) == 0) {
            tail = Math.exp(-x);
            term = x * Math.exp(-x);
            k = 2;
        } else {
            // twice the tail of the normal distribution above sqrt(value), integrated with Simpson's rule
            final double from = Math.sqrt(value);
            final double step = 1.0E-3;
            tail = 0.0;
            for (double t = from; t < from + 10.0; t += 2.0 * step) {
                tail += (density(t) + 4.0 * density(t + step) + density(t + 2.0 * step)) * step / 3.0;
            }
            tail *= 2.0;
            term = Math.sqrt(x) * Math.exp(-x) * 2.0 / Math.sqrt(Math.PI);
            k = 1;
        }
        for (; k < freedom; k += 2) {
            tail += term;
            term *= x / (k / 2.0 + 1.0);
        }
        return tail;
    }

    private static double density(final double t) {
        return Math.exp(-t * t / 2.0) / Math.sqrt(2.0 * Math.PI);
    }
}
