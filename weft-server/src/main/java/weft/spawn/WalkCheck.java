package weft.spawn;

import ca.spottedleaf.moonrise.common.util.SimpleThreadUnsafeRandom;
import it.unimi.dsi.fastutil.HashCommon;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.IntSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import weft.MainEpoch;
import weft.Verify;

/**
 * For the verify mode. Makes the same attempt once in Paper's order and once in the order of {@link SpawnWalk}, without
 * spawning anything. Every random number has a name (pack, step, purpose) and its value is a hash of the name, so both
 * orders see the same values however often and whenever they ask. Both write down each step that reaches Paper's position
 * check and passes it; the two lists must be equal. A hash also decides whether such a step ends the pack or the
 * attempt, as a spawn does.
 */
final class WalkCheck extends SpawnWalk {

    private enum Purpose {
        FREE_STEPS, MOVE, TYPE, GROUP_SIZE, NEXT
    }

    private record Step(int pack, int step, MobSpawnSettings.SpawnerData type, int x, int z, double distance) {
    }

    private long seed;
    private List<Step> steps;

    WalkCheck(final ServerLevel level) {
        super(level, null, level.random);
    }

    void compare(final LevelChunk chunk, final MobCategory category, final SpawnTables.Table table, final BlockPos start,
                 final int radius, final NaturalSpawner.SpawnState state, final IntSupplier maxSpawns, final long seed) {
        this.seed = seed;
        // A look at the structures can run chunk tasks, and then the second walk sees chunks that the first one could not use.
        // Such a pair says nothing, so both walk again. The last pair counts in any case.
        for (int left = 2; ; --left) {
            final int epoch = MainEpoch.now();
            final List<Step> paper = this.steps = new ArrayList<>();
            this.runPaper(chunk, category, start);
            final List<Step> weft = this.steps = new ArrayList<>();
            this.run(chunk, category, table, start, ALL_PACKS, false, radius, false, state, maxSpawns);
            if (epoch == MainEpoch.now() || left == 0) {
                // counted apart, because most attempts find nothing
                Verify.check(paper.isEmpty() ? "spawnwalk.nothing" : "spawnwalk.steps", paper.equals(weft), () -> category + " from " + start + ": " + weft + ", Paper " + paper);
                return;
            }
        }
    }

    /** The loop of NaturalSpawner.spawnCategoryForPosition. */
    private void runPaper(final LevelChunk chunk, final MobCategory category, final BlockPos start) {
        this.chunk = chunk;
        this.category = category;
        final BlockState startState = this.level.getBlockStateIfLoadedAndInBounds(start);
        if (startState == null || startState.isRedstoneConductor(chunk, start)) {
            return;
        }
        for (int pack = 0; pack < 3; ++pack) {
            int x = start.getX();
            int z = start.getZ();
            MobSpawnSettings.SpawnerData type = null;
            int limit = this.freeSteps(pack);
            for (int step = 0; step < limit; ++step) {
                final int move = this.move(pack, step);
                x += MOVE_X[move];
                z += MOVE_Z[move];
                final double distance = this.distanceIfAllowed(x, start.getY(), z);
                if (distance < 0.0) {
                    continue;
                }
                if (type == null) {
                    final Optional<MobSpawnSettings.SpawnerData> chosen = NaturalSpawner.getRandomSpawnMobAt(
                        this.level, this.level.structureManager(), this.level.getChunkSource().getGenerator(), category, this.typeRandom(pack), this.pos);
                    if (chosen.isEmpty()) {
                        break;
                    }
                    type = chosen.get();
                    limit = this.groupSize(pack, type);
                    final MobSpawnSettings.SpawnerData data = type;
                    Verify.check("spawnwalk.contains", NaturalSpawner.canSpawnMobAt(this.level, this.level.structureManager(),
                        this.level.getChunkSource().getGenerator(), category, type, this.pos), () -> this.pos + " " + data);
                }
                final int next = this.place(pack, step, type, distance, false);
                if (next == END) {
                    return;
                }
                if (next == NEXT_PACK) {
                    break;
                }
            }
        }
    }

    private long draw(final Purpose purpose, final int pack, final int step) {
        return HashCommon.mix(this.seed + HashCommon.mix((long)(purpose.ordinal() << 20 | pack << 16 | step) + 1L));
    }

    @Override
    int freeSteps(final int pack) {
        return Mth.ceil(new SimpleThreadUnsafeRandom(this.draw(Purpose.FREE_STEPS, pack, 0)).nextFloat() * 4.0F);
    }

    @Override
    int move(final int pack, final int step) {
        return new SimpleThreadUnsafeRandom(this.draw(Purpose.MOVE, pack, step)).nextInt(MOVES);
    }

    @Override
    RandomSource typeRandom(final int pack) {
        return new SimpleThreadUnsafeRandom(this.draw(Purpose.TYPE, pack, 0));
    }

    @Override
    int groupSize(final int pack, final MobSpawnSettings.SpawnerData type) {
        return type.minCount + new SimpleThreadUnsafeRandom(this.draw(Purpose.GROUP_SIZE, pack, 0)).nextInt(1 + type.maxCount - type.minCount);
    }

    @Override
    int place(final int pack, final int step, final MobSpawnSettings.SpawnerData type, final double distance, final boolean chosenHere) {
        final int range = type.type.getCategory().getDespawnDistance();
        if (!type.type.canSpawnFarFromPlayer() && distance > range * range || !SpawnPlacements.isSpawnPositionOk(type.type, this.level, this.pos)) {
            return NEXT_STEP;
        }
        this.steps.add(new Step(pack, step, type, this.pos.getX(), this.pos.getZ(), distance));
        final int next = (int)(this.draw(Purpose.NEXT, pack, step) >>> 60);
        return next == 0 ? END : next <= 3 ? NEXT_PACK : NEXT_STEP;
    }
}
