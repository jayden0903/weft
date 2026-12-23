package weft.spawn;

import java.util.function.IntSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.util.random.WeightedRandomList;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.entity.animal.Ocelot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressStructure;
import net.minecraft.world.level.material.FluidState;
import org.bukkit.entity.Ageable;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.world.ChunkPreview;
import weft.world.CellMasks;

/**
 * NaturalSpawner.spawnCategoryForPosition with the questions in another order. Three packs of mobs walk away from the start
 * block, and most steps end in a block where nothing of the category can spawn. Paper looks for the closest player, the biome,
 * the structures and a mob type before it looks at that block. Here the block comes first ({@link #mayPass}), and the
 * rest is only looked up for a step whose block passes.
 *
 * <p>Every random number is used for the same purpose as in Paper's code: the steps of a pack before its type is known, one
 * move per step, the type, the size of the group. Only the order in which they are drawn differs, and some are not drawn
 * whose value cannot matter. All are independent, so each outcome has the same probability.</p>
 *
 * <p>The verify mode replaces {@link #freeSteps}, {@link #move}, {@link #typeRandom}, {@link #groupSize} and {@link #place}, see
 * {@link WalkCheck}.</p>
 */
class SpawnWalk {

    static final Switch SWITCH = Switch.of("spawnwalk", true);

    static final int PACKS = 3;
    static final int ALL_PACKS = (1 << PACKS) - 1;
    /** In a river Paper gives up a pack of fish with this chance where it would choose the type. */
    static final double NO_FISH = 0.98F;
    /** The chance that not all packs of an attempt are given up. */
    static final double ANY_FISH = 1.0 - NO_FISH * NO_FISH * NO_FISH;
    /** x += nextInt(6) - nextInt(6), and the same for z: one draw for all 6^4 cases. */
    static final int MOVES = 6 * 6 * 6 * 6;
    static final byte[] MOVE_X = new byte[MOVES];
    static final byte[] MOVE_Z = new byte[MOVES];

    static {
        for (int i = 0; i < MOVES; ++i) {
            MOVE_X[i] = (byte)(i % 6 - i / 6 % 6);
            MOVE_Z[i] = (byte)(i / 36 % 6 - i / 216);
        }
    }

    /** What follows a step. */
    static final int NEXT_STEP = 0;
    static final int NEXT_PACK = 1;
    static final int END = 2;

    private static final double NOT_HERE = -1.0;

    final ServerLevel level;
    private final RandomSource random;
    private final RandomSource rulesRandom; // for SpawnPlacements.checkSpawnRules
    int reach; // so many chunks away from the start this and earlier attempts looked at blocks
    final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    private int[] stepX = new int[8];
    private int[] stepZ = new int[8];
    private int[] moves = new int[8 * PACKS]; // drawn before the walk, see SpawnRange

    // of the attempt
    LevelChunk chunk;
    MobCategory category;
    NaturalSpawner.SpawnState state;
    private boolean fishRolled; // the packs are those that Paper does not give up in a river
    private int maxSpawns;
    private int spawned;
    private boolean observed;
    // the section of the last step, all steps have the same height
    private LevelChunk stepChunk;
    private boolean stepEmpty; // nothing but air
    private long stepFluidCells;
    private long stepSolidQuarts;

    // of the pack
    private int inGroup;
    private SpawnGroupData groupData;

    SpawnWalk(final ServerLevel level, final RandomSource random, final RandomSource rulesRandom) {
        this.level = level;
        this.random = random;
        this.rulesRandom = rulesRandom;
    }

    /**
     * Only if nobody listens to PreCreatureSpawnEvent and the table does not say {@link SpawnTables#ANYWHERE}.
     *
     * @param packs     a bit per pack; less than all only for {@link #packsWithFish}
     * @param radius    nothing can spawn at a step that is closer to the start, see {@link SpawnRange}
     * @param arrives   whether a pack is known to get that far
     * @param maxSpawns asked at most once, before anything else than this class runs
     */
    final void run(final LevelChunk chunk, final MobCategory category, final SpawnTables.Table table, final BlockPos start,
                   final int packs, final boolean fishRolled, int radius, final boolean arrives, final NaturalSpawner.SpawnState state, final IntSupplier maxSpawns) {
        final BlockState startBlock = this.level.getBlockStateIfLoadedAndInBounds(start);
        if (startBlock == null || startBlock.isRedstoneConductor(chunk, start)) {
            return;
        }
        this.chunk = chunk;
        this.category = category;
        this.state = state;
        this.fishRolled = fishRolled;
        this.maxSpawns = Integer.MIN_VALUE;
        this.spawned = 0;
        this.observed = false;
        this.stepChunk = null;
        if (this.stepX.length < table.maxSteps()) {
            this.stepX = new int[table.maxSteps()];
            this.stepZ = new int[table.maxSteps()];
            this.moves = new int[table.maxSteps() * PACKS];
        }
        final boolean drawn = radius > 0;
        int far = packs; // the packs that get far enough
        if (drawn) {
            do {
                far = this.drawMoves(packs, table.maxSteps(), radius);
            } while (far == 0 && arrives);
        }

        final int y = start.getY();
        for (int left = packs; left != 0; left &= left - 1) {
            final int pack = Integer.numberOfTrailingZeros(left);
            if (radius > 0 && (far >> pack & 1) == 0) {
                continue;
            }
            final int freeSteps = this.freeSteps(pack);
            MobSpawnSettings.SpawnerData type = null;
            int limit = table.maxSteps();
            int checked = 0; // steps that are known not to choose the type
            this.inGroup = 0;
            this.groupData = null;
            int x = start.getX();
            int z = start.getZ();
            for (int step = 0; step < limit; ++step) {
                final int move = drawn ? this.moves[pack * table.maxSteps() + step] : this.move(pack, step);
                x += MOVE_X[move];
                z += MOVE_Z[move];
                if (type == null) {
                    this.stepX[step] = x;
                    this.stepZ[step] = z;
                }
                if (!this.observed && (radius > 0 && SpawnRange.isWithin(x - start.getX(), z - start.getZ(), radius) || !this.mayPass(table.places(), x, y, z))) {
                    continue;
                }
                if (this.maxSpawns == Integer.MIN_VALUE) {
                    this.maxSpawns = maxSpawns.getAsInt();
                }
                double distance = NOT_HERE;
                int chosenAt = -1;
                if (type == null) {
                    // The first step at the right distance chooses the type, if it is one of the free steps. Catch up on the skipped ones.
                    final int end = Math.min(step + 1, freeSteps);
                    for (chosenAt = checked; chosenAt < end; ++chosenAt) {
                        distance = this.distanceIfAllowed(this.stepX[chosenAt], y, this.stepZ[chosenAt]);
                        if (distance != NOT_HERE) {
                            break;
                        }
                    }
                    if (chosenAt == end) {
                        if (end == freeSteps) {
                            break; // Paper's loop ends without a type
                        }
                        checked = end;
                        continue;
                    }
                    this.stepChunk = null; // the look at the structures can load chunks, which runs plugin code
                    type = this.chooseType(this.typeRandom(pack));
                    if (type == null) {
                        break;
                    }
                    limit = this.groupSize(pack, type);
                    if (chosenAt != step && step >= limit) {
                        break; // Paper compares with the new limit before the next step, never at the step that chose the type
                    }
                }
                if (chosenAt != step) {
                    distance = this.distanceIfAllowed(x, y, z);
                    if (distance == NOT_HERE) {
                        continue;
                    }
                }
                final int next = this.place(pack, step, type, distance, chosenAt == step);
                // it may have run plugin code
                this.observed = SpawnLoop.isObserved();
                this.stepChunk = null;
                radius = 0; // the players may be somewhere else
                if (next == END) {
                    return;
                }
                if (next == NEXT_PACK) {
                    break;
                }
            }
        }
    }

    /** Returns the packs with a step that is not closer to the start than the radius. */
    private int drawMoves(final int packs, final int steps, final int radius) {
        int far = 0;
        for (int left = packs; left != 0; left &= left - 1) {
            final int pack = Integer.numberOfTrailingZeros(left);
            int x = 0;
            int z = 0;
            for (int step = 0; step < steps; ++step) {
                final int move = this.move(pack, step);
                this.moves[pack * steps + step] = move;
                x += MOVE_X[move];
                z += MOVE_Z[move];
                far |= SpawnRange.isWithin(x, z, radius) ? 0 : 1 << pack;
            }
        }
        return far;
    }

    /**
     * Rolls for the fish of each pack before it walks, and again until some pack gets them. Only if every biome that the packs can
     * reach has no fish or the roll: a pack without fish has no effect there, wherever it walks.
     */
    static int packsWithFish(final RandomSource random) {
        final double roll = random.nextDouble() * ANY_FISH;
        int first = 0;
        for (double before = 1.0 - NO_FISH; first < PACKS - 1 && roll >= before; before += (1.0 - before) * (1.0 - NO_FISH)) {
            ++first;
        }
        int packs = 1 << first;
        for (int pack = first + 1; pack < PACKS; ++pack) {
            packs |= random.nextFloat() < 0.98F ? 0 : 1 << pack;
        }
        return packs;
    }

    int freeSteps(final int pack) {
        return Mth.ceil(this.random.nextFloat() * 4.0F);
    }

    int move(final int pack, final int step) {
        return this.random.nextInt(MOVES);
    }

    RandomSource typeRandom(final int pack) {
        return this.random;
    }

    int groupSize(final int pack, final MobSpawnSettings.SpawnerData type) {
        return type.minCount + this.random.nextInt(1 + type.maxCount - type.minCount);
    }

    /**
     * False proves that SpawnPlacements.isSpawnPositionOk is false here for every type of the category, or that the chunk is
     * not loaded.
     */
    private boolean mayPass(final int places, final int x, final int y, final int z) {
        LevelChunk chunk = this.stepChunk;
        if (chunk == null || chunk.locX != x >> 4 || chunk.locZ != z >> 4) {
            this.stepChunk = chunk = this.level.weft$chunk(x >> 4, z >> 4);
            this.reach = Math.max(this.reach, Math.max(Math.abs((x >> 4) - this.chunk.locX), Math.abs((z >> 4) - this.chunk.locZ)));
            if (chunk == null) {
                return false;
            }
            // an attempt can start one block above the world, where everything is air
            final LevelChunkSection[] sections = chunk.getSections();
            final int index = (y >> 4) - this.level.getMinSectionY();
            final LevelChunkSection section = index < sections.length ? sections[index] : null;
            this.stepEmpty = section == null || section.hasOnlyAir();
            this.stepFluidCells = section == null || (places & (SpawnTables.WATER | SpawnTables.LAVA)) == 0 ? 0L : section.weft$fluidCells();
            this.stepSolidQuarts = section == null || (places & SpawnTables.GROUND) == 0 ? 0L : section.weft$solidQuarts();
        }
        final long cell = CellMasks.bit(x & 15, y & 15, z & 15);

        if ((this.stepFluidCells & cell) != 0L) {
            final FluidState fluid = chunk.getFluidState(x, y, z);
            if ((places & SpawnTables.WATER) != 0 && fluid.is(FluidTags.WATER) || (places & SpawnTables.LAVA) != 0 && fluid.is(FluidTags.LAVA)) {
                return true;
            }
        }
        // in an empty section only its lowest blocks can have a floor
        if ((places & SpawnTables.GROUND) != 0 && (this.stepSolidQuarts & cell) == 0L && !(this.stepEmpty && (y & 15) != 0)) {
            final BlockState block = chunk.getBlockStateFinal(x, y, z);
            return block.getFluidState().isEmpty() && !block.weft$alwaysConductor && chunk.getBlockStateFinal(x, y - 1, z).weft$maybeFloor();
        }
        return false;
    }

    /** The squared distance to the closest player, or {@link #NOT_HERE} if Paper goes on to the next step. Moves {@link #pos}. */
    final double distanceIfAllowed(final int x, final int y, final int z) {
        this.pos.set(x, y, z);
        final Player player = this.level.getNearestPlayer(x + 0.5, y, z + 0.5, -1.0, false);
        if (player == null) {
            return NOT_HERE;
        }
        final double distance = player.distanceToSqr(x + 0.5, y, z + 0.5);
        return this.level.isLoadedAndInBounds(this.pos) && NaturalSpawner.isRightDistanceToPlayerAndSpawnPoint(this.level, this.chunk, this.pos, distance) ? distance : NOT_HERE;
    }

    /** NaturalSpawner.getRandomSpawnMobAt */
    private MobSpawnSettings.SpawnerData chooseType(final RandomSource random) {
        final Holder<Biome> biome = this.level.getBiome(this.pos);
        if (this.fishRolled) {
            if (Weft.VERIFY) {
                Verify.check("spawnlayers.fish", biome.is(BiomeTags.REDUCED_WATER_AMBIENT_SPAWNS) || this.mobsAt(biome).isEmpty(), () -> biome + " at " + this.pos);
            }
        } else if (this.category == MobCategory.WATER_AMBIENT && biome.is(BiomeTags.REDUCED_WATER_AMBIENT_SPAWNS) && random.nextFloat() < 0.98F) {
            return null;
        }
        return this.mobsAt(biome).getRandom(random).orElse(null);
    }

    /** NaturalSpawner.mobsAt */
    private WeightedRandomList<MobSpawnSettings.SpawnerData> mobsAt(final Holder<Biome> biome) {
        return NaturalSpawner.isInNetherFortressBounds(this.pos, this.level, this.category, this.level.structureManager())
            ? NetherFortressStructure.FORTRESS_ENEMIES
            : this.level.getChunkSource().getGenerator().getMobsAt(biome, this.level.structureManager(), this.category, this.pos);
    }

    /** The rest of Paper's loop body. {@link #pos} is the block of the step. */
    int place(final int pack, final int step, final MobSpawnSettings.SpawnerData type, final double distance, final boolean chosenHere) {
        final NaturalSpawner.PreSpawnStatus status = this.canPlace(type, distance, chosenHere);
        if (status == NaturalSpawner.PreSpawnStatus.ABORT || status == NaturalSpawner.PreSpawnStatus.CANCELLED) {
            this.level.getChunkSource().chunkMap.updateFailurePlayerMobTypeMap(this.pos.getX() >> 4, this.pos.getZ() >> 4, this.category);
        }
        if (status == NaturalSpawner.PreSpawnStatus.ABORT) {
            return END;
        }
        if (status != NaturalSpawner.PreSpawnStatus.SUCCESS || !this.state.canSpawn(type.type, this.pos, this.chunk)) {
            return NEXT_STEP;
        }
        ChunkPreview.pauseReaders();
        final Mob mob = NaturalSpawner.getMobForSpawn(this.level, type.type);
        if (mob == null) {
            return END;
        }
        mob.moveTo(this.pos.getX() + 0.5, this.pos.getY(), this.pos.getZ() + 0.5, this.level.random.nextFloat() * 360.0F, 0.0F);
        if (!NaturalSpawner.isValidPositionForMob(this.level, mob, distance)) {
            return NEXT_STEP;
        }
        this.groupData = mob.finalizeSpawn(this.level, this.level.getCurrentDifficultyAt(mob.blockPosition()), EntitySpawnReason.NATURAL, this.groupData);
        this.level.addFreshEntityWithPassengers(mob, mob instanceof Ocelot && !((Ageable)mob.getBukkitEntity()).isAdult() ? SpawnReason.OCELOT_BABY : SpawnReason.NATURAL);
        if (!mob.isRemoved()) {
            ++this.spawned;
            ++this.inGroup;
            this.state.afterSpawn(mob, this.chunk);
            this.level.getChunkSource().chunkMap.updatePlayerMobTypeMap(mob);
        }
        if (this.spawned >= mob.getMaxSpawnClusterSize() || this.spawned >= this.maxSpawns) {
            return END;
        }
        return mob.isMaxGroupSizeReached(this.inGroup) ? NEXT_PACK : NEXT_STEP;
    }

    /** NaturalSpawner.isValidSpawnPostitionForType. Without listeners the event is not made, and the block is asked before the lists. */
    private NaturalSpawner.PreSpawnStatus canPlace(final MobSpawnSettings.SpawnerData data, final double distance, final boolean chosenHere) {
        if (SpawnLoop.isObserved()) { // asked again, because the choice of the type may have loaded a chunk
            return NaturalSpawner.isValidSpawnPostitionForType(this.level, this.category, this.level.structureManager(), this.level.getChunkSource().getGenerator(), data, this.pos, distance);
        }
        final boolean success = this.mayPlace(data, distance, chosenHere)
            && this.level.noCollision(data.type.getSpawnAABB(this.pos.getX() + 0.5, this.pos.getY(), this.pos.getZ() + 0.5));
        return success ? NaturalSpawner.PreSpawnStatus.SUCCESS : NaturalSpawner.PreSpawnStatus.FAIL;
    }

    /** All but the collisions with blocks and entities. */
    final boolean mayPlace(final MobSpawnSettings.SpawnerData data, final double distance, final boolean chosenHere) {
        final EntityType<?> type = data.type;
        final int despawnDistance = type.getCategory().getDespawnDistance();
        return type.getCategory() != MobCategory.MISC
            && (type.canSpawnFarFromPlayer() || !(distance > despawnDistance * despawnDistance))
            && type.canSummon()
            && SpawnPlacements.isSpawnPositionOk(type, this.level, this.pos)
            && (chosenHere || this.mobsAt(this.level.getBiome(this.pos)).unwrap().contains(data)) // the list it was just taken from contains it
            && SpawnPlacements.checkSpawnRules(type, this.level, EntitySpawnReason.NATURAL, this.pos, this.rulesRandom);
    }
}
