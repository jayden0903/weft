package weft.team;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BaseSpawner;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.BeaconBlockEntity;
import net.minecraft.world.level.block.entity.BeehiveBlockEntity;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.entity.BlastFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BrewingStandBlockEntity;
import net.minecraft.world.level.block.entity.CalibratedSculkSensorBlockEntity;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.block.entity.ConduitBlockEntity;
import net.minecraft.world.level.block.entity.CrafterBlockEntity;
import net.minecraft.world.level.block.entity.CreakingHeartBlockEntity;
import net.minecraft.world.level.block.entity.DaylightDetectorBlockEntity;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.level.block.entity.SculkCatalystBlockEntity;
import net.minecraft.world.level.block.entity.SculkSensorBlockEntity;
import net.minecraft.world.level.block.entity.SculkShriekerBlockEntity;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.entity.SmokerBlockEntity;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.level.block.entity.TheEndGatewayBlockEntity;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity;
import net.minecraft.world.level.block.entity.trialspawner.TrialSpawner;
import net.minecraft.world.level.block.entity.vault.VaultBlockEntity;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;

/**
 * Where the block entities of an area are that have ticks, and how far each of them can touch something: which second halves of players have to wait until these ticks are over.
 *
 * <p>Those that sleep are here too, because another one can wake them, and those that are gone until this is made anew. So a player can wait for nothing, but nobody begins too early.</p>
 *
 * <p>Written by the server thread between two passes, read by all who make a plan.</p>
 */
public final class BlocksNear {

    /** From the middle of the box of a player's turn to its sides at most. Whoever is wider, as one who flies, waits. */
    private static final double ROOM = 4.0;
    /** Cells of 16 blocks for those that reach no farther than this, for all others of 64. */
    private static final double SHORT = 8.0;
    private static final int SHORT_SHIFT = 4;
    private static final int LONG_SHIFT = 6;
    private static final int BOX = PlayerPlan.BOX;
    /** A wire carries power so far, and what stands at its end does something at once. */
    private static final double POWER = 18.0;

    private final Long2IntOpenHashMap shortCells = cells();
    private final Long2IntOpenHashMap longCells = cells();
    /** For each one the box that it can touch, as {@link PlayerPlan#box} has them. */
    private double[] boxes = new double[64 * BOX];
    private int count;
    /** Entries of the cells: whose box, and the next one of the same cell. */
    private int[] whose = new int[256];
    private int[] next = new int[256];
    private int entries;
    /** Somebody of whom nobody knows what he touches. */
    private boolean unknown;
    /** These reach players far away, but only in every 80th and in every 40th tick. */
    private boolean beacons;
    private boolean conduits;
    /** Those whose reach is a number in them that anybody can write. For each one the reach that this knows, and what it was made of: two numbers and up to three objects, see {@link #isSame}. */
    private BlockEntity[] elastic = new BlockEntity[8];
    private double[] known = new double[8];
    private long[] numbers = new long[8];
    private Object[] parts = new Object[8 * PARTS];
    private int elastics;
    private static final int PARTS = 3;

    private static Long2IntOpenHashMap cells() {
        final Long2IntOpenHashMap cells = new Long2IntOpenHashMap();
        cells.defaultReturnValue(-1);
        return cells;
    }

    /** All of the list, and nobody else. */
    public void make(final List<TickingBlockEntity> tickers) {
        this.shortCells.clear();
        this.longCells.clear();
        this.count = this.entries = 0;
        Arrays.fill(this.elastic, 0, this.elastics, null);
        Arrays.fill(this.parts, 0, this.elastics * PARTS, null);
        this.elastics = 0;
        this.unknown = this.beacons = this.conduits = false;
        this.add(tickers);
    }

    public void add(final List<TickingBlockEntity> tickers) {
        for (int i = 0, size = tickers.size(); i < size; ++i) {
            final TickingBlockEntity ticker = tickers.get(i);
            if (ticker.isRemoved()) {
                continue;
            }
            final BlockEntity blockEntity = ticker.weft$blockEntity();
            final double reach = blockEntity == null || ticker.weft$mayRunPluginCode() ? -1.0 : reach(blockEntity);
            if (reach < 0.0) {
                this.unknown = true;
                continue;
            }
            this.beacons |= blockEntity instanceof BeaconBlockEntity;
            this.conduits |= blockEntity instanceof ConduitBlockEntity;
            this.add(ticker.getPos(), reach);
            if (canReachElse(blockEntity)) {
                this.keep(blockEntity, reach);
            }
        }
    }

    private void keep(final BlockEntity blockEntity, final double reach) {
        final int one = this.elastics++;
        if (one == this.elastic.length) {
            this.elastic = Arrays.copyOf(this.elastic, one * 2);
            this.known = Arrays.copyOf(this.known, one * 2);
            this.numbers = Arrays.copyOf(this.numbers, one * 2);
            this.parts = Arrays.copyOf(this.parts, one * 2 * PARTS);
        }
        this.elastic[one] = blockEntity;
        this.known[one] = reach;
        this.remember(one, blockEntity);
    }

    private void forget(final int one) {
        final int last = --this.elastics;
        this.elastic[one] = this.elastic[last];
        this.elastic[last] = null;
        this.known[one] = this.known[last];
        this.numbers[one] = this.numbers[last];
        System.arraycopy(this.parts, last * PARTS, this.parts, one * PARTS, PARTS);
        Arrays.fill(this.parts, last * PARTS, (last + 1) * PARTS, null);
    }

    private void remember(final int one, final BlockEntity blockEntity) {
        final int at = one * PARTS;
        if (blockEntity instanceof final SpawnerBlockEntity block) {
            final BaseSpawner spawner = block.getSpawner();
            this.parts[at] = spawner;
            this.numbers[one] = numbers(spawner.requiredPlayerRange, spawner.spawnRange);
        } else if (blockEntity instanceof final VaultBlockEntity vault) {
            this.parts[at] = vault.getConfig();
        } else if (blockEntity instanceof final TrialSpawnerBlockEntity block) {
            final TrialSpawner spawner = block.getTrialSpawner();
            this.parts[at] = spawner;
            this.parts[at + 1] = spawner.normalConfig;
            this.parts[at + 2] = spawner.ominousConfig;
            this.numbers[one] = numbers(spawner.requiredPlayerRange, 0);
        }
    }

    /** Whether the reach is made of the same as before. There can be hundreds of them, and this is asked in each tick, so it only compares. */
    private boolean isSame(final int one, final BlockEntity blockEntity) {
        final int at = one * PARTS;
        if (blockEntity instanceof final SpawnerBlockEntity block) {
            final BaseSpawner spawner = block.getSpawner();
            return spawner == this.parts[at] && this.numbers[one] == numbers(spawner.requiredPlayerRange, spawner.spawnRange);
        } else if (blockEntity instanceof final VaultBlockEntity vault) {
            return vault.getConfig() == this.parts[at];
        } else if (blockEntity instanceof final TrialSpawnerBlockEntity block) {
            final TrialSpawner spawner = block.getTrialSpawner();
            return spawner == this.parts[at] && spawner.normalConfig == this.parts[at + 1] && spawner.ominousConfig == this.parts[at + 2] && this.numbers[one] == numbers(spawner.requiredPlayerRange, 0);
        }
        return false;
    }

    private static long numbers(final int first, final int second) {
        return (long)first << 32 | second & 0xFFFFFFFFL;
    }

    /** Before each plan: a plugin can give a spawner another range without anybody else hearing of it, see {@code CreatureSpawner.setSpawnRange} with {@code Block.getState(false)}. */
    public void lookAgain() {
        for (int i = this.elastics - 1; i >= 0; --i) { // backwards: the last one comes to the place of one that is gone
            final BlockEntity blockEntity = this.elastic[i];
            if (blockEntity.isRemoved()) { // if it comes back it has a new ticker
                this.forget(i);
                continue;
            } else if (this.isSame(i, blockEntity)) {
                continue;
            }
            this.remember(i, blockEntity);
            final double reach = reach(blockEntity);
            if (reach < 0.0) {
                this.unknown = true;
            } else if (reach > this.known[i]) { // the smaller box stays as well
                this.add(blockEntity.getBlockPos(), reach);
                this.known[i] = reach;
            }
        }
    }

    /** How many it knows, with those that are gone. */
    public int size() {
        return this.count;
    }

    /** For a test: how many of them can get another reach. */
    int elastics() {
        return this.elastics;
    }

    /** Whether all of them touch only what is near them in this tick. */
    public boolean areAllNear(final long gameTime) {
        return !this.unknown && !(this.beacons && gameTime % 80L == 0L) && !(this.conduits && gameTime % 40L == 0L);
    }

    void add(final BlockPos pos, final double reach) {
        final int one = this.count++;
        if (this.boxes.length < this.count * BOX) {
            this.boxes = Arrays.copyOf(this.boxes, this.boxes.length * 2);
        }
        final double[] boxes = this.boxes;
        final int at = one * BOX;
        boxes[at] = pos.getX() - reach;
        boxes[at + 1] = pos.getX() + 1 + reach;
        boxes[at + 2] = pos.getZ() - reach;
        boxes[at + 3] = pos.getZ() + 1 + reach;
        boxes[at + 4] = pos.getY() - reach;
        boxes[at + 5] = pos.getY() + 1 + reach;
        final boolean isShort = reach <= SHORT;
        final Long2IntOpenHashMap cells = isShort ? this.shortCells : this.longCells;
        final int shift = isShort ? SHORT_SHIFT : LONG_SHIFT;
        // a player in any of these cells can meet it
        for (int x = cell(boxes[at] - ROOM, shift), toX = cell(boxes[at + 1] + ROOM, shift); x <= toX; ++x) {
            for (int z = cell(boxes[at + 2] - ROOM, shift), toZ = cell(boxes[at + 3] + ROOM, shift); z <= toZ; ++z) {
                for (int y = cell(boxes[at + 4] - ROOM, shift), toY = cell(boxes[at + 5] + ROOM, shift); y <= toY; ++y) {
                    if (this.entries == this.whose.length) {
                        this.whose = Arrays.copyOf(this.whose, this.entries * 2);
                        this.next = Arrays.copyOf(this.next, this.entries * 2);
                    }
                    this.whose[this.entries] = one;
                    this.next[this.entries] = cells.put(key(x, y, z), this.entries);
                    ++this.entries;
                }
            }
        }
    }

    private static int cell(final double at, final int shift) {
        return Mth.floor(at) >> shift;
    }

    private static long key(final int x, final int y, final int z) {
        return (x & 0x3FFFFFL) << 42 | (z & 0x3FFFFFL) << 20 | y & 0xFFFFFL;
    }

    /** Any thread, while nobody writes: whether something of one of them can be in the box of the turn at this place. */
    boolean meets(final double[] turns, final int place) {
        final int at = place * BOX;
        final double x = (turns[at] + turns[at + 1]) * 0.5;
        final double z = (turns[at + 2] + turns[at + 3]) * 0.5;
        final double y = (turns[at + 4] + turns[at + 5]) * 0.5;
        if (!(turns[at + 1] - x <= ROOM && turns[at + 3] - z <= ROOM && turns[at + 5] - y <= ROOM)) { // also if it is no number
            return true;
        }
        return this.meets(turns, at, this.shortCells, key(cell(x, SHORT_SHIFT), cell(y, SHORT_SHIFT), cell(z, SHORT_SHIFT)))
            || this.meets(turns, at, this.longCells, key(cell(x, LONG_SHIFT), cell(y, LONG_SHIFT), cell(z, LONG_SHIFT)));
    }

    private boolean meets(final double[] turns, final int at, final Long2IntOpenHashMap cells, final long key) {
        final double[] boxes = this.boxes;
        for (int entry = cells.get(key); entry >= 0; entry = this.next[entry]) {
            final int its = this.whose[entry] * BOX;
            if (turns[at] <= boxes[its + 1] && turns[at + 1] >= boxes[its] && turns[at + 2] <= boxes[its + 3] && turns[at + 3] >= boxes[its + 2] && turns[at + 4] <= boxes[its + 5]
                && turns[at + 5] >= boxes[its + 4]) {
                return true;
            }
        }
        return false;
    }

    // ---- how far

    @FunctionalInterface
    private interface Reach {
        double of(BlockEntity blockEntity);
    }

    /** Only the server's own classes: whoever derives one can do anything in it. */
    private static final Map<Class<?>, Reach> REACHES = new IdentityHashMap<>();

    private static void known(final Class<? extends BlockEntity> type, final Reach reach) {
        REACHES.put(type, reach);
    }

    private static void known(final double reach, final List<Class<? extends BlockEntity>> types) {
        for (final Class<? extends BlockEntity> type : types) {
            known(type, any -> reach);
        }
    }

    static {
        // what they have in them, their block, and what lies on them or falls out of them
        known(3.0, List.of(FurnaceBlockEntity.class, BlastFurnaceBlockEntity.class, SmokerBlockEntity.class, CampfireBlockEntity.class, BrewingStandBlockEntity.class, CrafterBlockEntity.class,
            JukeboxBlockEntity.class));
        known(4.0, List.of(BeehiveBlockEntity.class, ShulkerBoxBlockEntity.class, BellBlockEntity.class, TheEndGatewayBlockEntity.class, ConduitBlockEntity.class));
        known(14.0, List.of(BeaconBlockEntity.class)); // whoever sees that it is finished
        known(POWER, List.of(DaylightDetectorBlockEntity.class, SculkSensorBlockEntity.class, CalibratedSculkSensorBlockEntity.class, SculkShriekerBlockEntity.class, PistonMovingBlockEntity.class));
        known(40.0, List.of(SculkCatalystBlockEntity.class, CreakingHeartBlockEntity.class));
        known(HopperBlockEntity.class, BlocksNear::ofHopper);
        known(SpawnerBlockEntity.class, spawner -> {
            final BaseSpawner itself = ((SpawnerBlockEntity)spawner).getSpawner();
            return !weft.entity.ClassInfo.isVanilla(itself.getClass()) ? -1.0 : Math.max(itself.requiredPlayerRange, itself.spawnRange + 1) + 2.0;
        });
        known(TrialSpawnerBlockEntity.class, block -> {
            final TrialSpawner spawner = ((TrialSpawnerBlockEntity)block).getTrialSpawner();
            return Math.max(spawner.getRequiredPlayerRange(), Math.max(spawner.getNormalConfig().spawnRange(), spawner.getOminousConfig().spawnRange()) + 1) + 4.0;
        });
        known(VaultBlockEntity.class, vault -> Math.max(((VaultBlockEntity)vault).getConfig().activationRange(), ((VaultBlockEntity)vault).getConfig().deactivationRange()) + 2.0);
    }

    /** It pulls and pushes items. A record that it puts into a jukebox gives power. */
    private static double ofHopper(final BlockEntity hopper) {
        final Level level = hopper.getLevel();
        final Direction to = hopper.getBlockState().hasProperty(HopperBlock.FACING) ? hopper.getBlockState().getValue(HopperBlock.FACING) : Direction.DOWN;
        final BlockPos into = hopper.getBlockPos().relative(to);
        return level == null || !level.hasChunkAt(into) || level.getBlockState(into).is(Blocks.JUKEBOX) ? POWER : 3.0;
    }

    /** Whether how far it reaches can change without its block. */
    public static boolean canReachElse(final BlockEntity blockEntity) {
        return blockEntity instanceof SpawnerBlockEntity || blockEntity instanceof TrialSpawnerBlockEntity || blockEntity instanceof VaultBlockEntity;
    }

    /** So far from its block something can be that it reads or writes in its tick, or -1 if nobody knows. */
    static double reach(@Nullable final BlockEntity blockEntity) {
        final Reach reach = blockEntity == null ? null : REACHES.get(blockEntity.getClass());
        final double far = reach == null ? -1.0 : reach.of(blockEntity);
        return far <= 128.0 ? far : -1.0;
    }
}
