package weft.engine;

import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.ChunkEntitySlices;
import it.unimi.dsi.fastutil.HashCommon;
import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.Container;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.WorldlyContainerHolder;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.BlastFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BrewingStandBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.DispenserBlockEntity;
import net.minecraft.world.level.block.entity.DropperBlockEntity;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraft.world.level.block.entity.Hopper;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.entity.SmokerBlockEntity;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.world.level.block.entity.TrappedChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import org.bukkit.event.inventory.HopperInventorySearchEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import weft.MainEpoch;
import weft.Verify;
import weft.Weft;
import weft.entity.ClassInfo;
import weft.state.Shared;

/**
 * Before the block entities tick, workers find the hoppers that will neither push nor pull anything this tick. At the
 * hopper's turn the main thread skips the search if nothing the answer was based on has changed since. All transfers
 * still happen on the main thread, in Paper's order.
 *
 * <p>A hopper gets the answer "idle" only if Paper's code would return false without side effects. Everything unusual (loot
 * tables, composters, containers of plugins, chunks that are not loaded, entities with an inventory) has no answer.</p>
 *
 * <p>What can invalidate an answer:</p>
 * <ul>
 * <li>a change to one of the blocks or containers it looked at: {@link #changed}</li>
 * <li>an entity that appeared in a chunk section, or a chunk whose status changed: {@link #appeared}</li>
 * <li>a listener or a chunk task that ran: {@link MainEpoch}, without the polls that found no task ({@link #polledNothing})</li>
 * <li>block entities or tickers of a plugin in the list: then no answer is used at all</li>
 * </ul>
 *
 * <p>One loop at a time, so there are no answers while several areas tick: {@link Shared}. Then the areas are what runs at the same time.</p>
 */
public final class HopperPrecheck {

    public static final Feature FEATURE = Feature.of("hopperPrecheck");

    /**
     * Hoppers that looked for items in the last tick, those on cooldown do not count. A loop pays for itself from about
     * 300 on, but below this it saves less than 0.05 ms, which is not worth waking the workers for.
     */
    private static final int MIN_HOPPERS = 512;
    private static final int GRAIN = 128;

    // Five slots fit into a long: the hopper, what it points to, what is above it, the other halves of two double chests.
    private static final int SLOT_BITS = 12;
    private static final int SLOT_MASK = (1 << SLOT_BITS) - 1;

    /** Containers whose content changes only together with {@link BlockEntity#setChanged()}, and whose methods only read. */
    private static final Set<Class<?>> KNOWN = Set.of(
        ChestBlockEntity.class, TrappedChestBlockEntity.class, BarrelBlockEntity.class, ShulkerBoxBlockEntity.class,
        DispenserBlockEntity.class, DropperBlockEntity.class, HopperBlockEntity.class, FurnaceBlockEntity.class,
        BlastFurnaceBlockEntity.class, SmokerBlockEntity.class, BrewingStandBlockEntity.class
    );

    /** By slot of the position: the round in which it changed last. */
    private static final int[] CHANGED_IN = new int[1 << SLOT_BITS];
    private static int lastRound;
    /** The round whose answers can be used now, or -1. */
    private static int round = -1;
    private static int epoch;
    private static int idlePolls;
    private static int appeared;
    private static int appearedBefore;
    /** Set by any thread that meets a ticker of a plugin, cleared by the main thread before the loop. */
    private static boolean foreign;

    // verify only
    private static int changes;
    private static int changesBefore;

    private HopperPrecheck() {
    }

    // ---- main thread: notifications

    /** A block, its block entity or the content of its container changes. */
    public static void changed(final BlockPos pos) {
        if (round >= 0) {
            CHANGED_IN[slot(pos)] = round;
        }
        if (Weft.VERIFY) {
            ++changes;
        }
    }

    /** An entity entered a chunk section, or a chunk changed its status, which hides or shows its blocks and entities. */
    public static void appeared() {
        if (round >= 0) {
            ++appeared;
        }
    }

    /** The main epoch moved by two although no task ran. */
    public static void polledNothing() {
        if (!Shared.isShared()) {
            idlePolls += 2;
        }
    }

    // ---- main thread: the round

    /** Called before the block entities of a level tick, with the list as it will be ticked. */
    public static void open(final ServerLevel level, final List<TickingBlockEntity> tickers, final boolean runsNormally) {
        if (Shared.isShared()) {
            return;
        }
        round = -1;
        final int hoppers = level.weft$hopperChecks;
        level.weft$hopperChecks = 0;
        if (hoppers < MIN_HOPPERS || !runsNormally || !FEATURE.on()
            || level.captureBlockStates || level.captureTreeGeneration || !level.capturedTileEntities.isEmpty()
            || HopperInventorySearchEvent.getHandlerList().getRegisteredListeners().length != 0
            || InventoryMoveItemEvent.getHandlerList().getRegisteredListeners().length != 0
            || InventoryPickupItemEvent.getHandlerList().getRegisteredListeners().length != 0) {
            return;
        }
        final int next = ++lastRound;
        foreign = false;
        if (WeftEngine.parallelFor(FEATURE, tickers.size(), GRAIN, (from, to) -> check(level, tickers, from, to, next)) && !foreign) {
            round = next;
            epoch = MainEpoch.now() - idlePolls;
            appearedBefore = appeared;
        }
    }

    public static void close() {
        if (!Shared.isShared()) {
            round = -1;
        }
    }

    /** Whether this hopper, whose cooldown is over, does nothing now. */
    public static boolean isIdle(final HopperBlockEntity hopper) {
        if (Shared.isShared()) {
            return false;
        }
        ++((ServerLevel)hopper.getLevel()).weft$hopperChecks;
        if (hopper.weft$idleRound != round || epoch != MainEpoch.now() - idlePolls || appeared != appearedBefore) {
            return false;
        }
        for (long slots = hopper.weft$idleSlots; slots != 0L; slots >>>= SLOT_BITS) {
            if (CHANGED_IN[(int)slots & SLOT_MASK] == round) {
                return false;
            }
        }
        if (Weft.VERIFY) {
            changesBefore = changes;
        }
        return true;
    }

    /** Verify only: Paper's code ran for a hopper that is idle according to {@link #isIdle}. */
    public static void verify(final HopperBlockEntity hopper, final boolean moved) {
        final boolean same = !moved && changes == changesBefore && hopper.cooldownTime == 0
            && appeared == appearedBefore && epoch == MainEpoch.now() - idlePolls;
        Verify.check("hopper_precheck", same, () -> hopper.getBlockPos() + " moved=" + moved + " cooldown=" + hopper.cooldownTime);
    }

    // ---- any thread, while the world stands still

    private static void check(final ServerLevel level, final List<TickingBlockEntity> tickers, final int from, final int to, final int round) {
        if (foreign) {
            return; // no answer will be used
        }
        for (int i = from; i < to; ++i) {
            final TickingBlockEntity ticker = tickers.get(i);
            if (ticker.isRemoved()) {
                continue;
            }
            if (ticker.weft$mayRunPluginCode()) {
                foreign = true;
                return;
            }
            // one that becomes ready later in the tick was changed by another hopper
            if (ticker.weft$blockEntity() instanceof final HopperBlockEntity hopper && hopper.cooldownTime <= 1) {
                try {
                    final long slots = idleSlots(level, hopper);
                    if (slots >= 0L) {
                        hopper.weft$idleSlots = slots;
                        hopper.weft$idleRound = round;
                    }
                } catch (final WeftAbort noAnswer) {
                    FEATURE.aborts.increment();
                }
            }
        }
    }

    /**
     * If the hopper is idle: the slots of all positions that this depends on, packed into one number. Otherwise -1.
     * The rules are those of HopperBlockEntity.tryMoveItems, ejectItems and suckInItems.
     */
    private static long idleSlots(final ServerLevel level, final HopperBlockEntity hopper) {
        final BlockPos pos = hopper.getBlockPos();
        final LevelChunk chunk = chunkAt(level, pos);
        if (chunk == null || hopper.lootTable != null) {
            return -1L;
        }
        final BlockState state = chunk.getBlockState(pos);
        if (!(state.getBlock() instanceof HopperBlock) || !state.getValue(HopperBlock.ENABLED)) {
            return -1L; // a locked hopper is as cheap without an answer
        }
        boolean empty = true;
        boolean full = true;
        for (final ItemStack stack : hopper.getContents()) {
            final boolean none = stack.isEmpty();
            empty &= none;
            full &= !none && stack.getCount() == stack.getMaxStackSize();
        }
        long slots = slot(pos);
        if (!empty) {
            slots = addIfNothingFits(slots, level, hopper, pos.relative(hopper.weft$facing()));
        }
        if (!full && slots > 0L) {
            slots = addIfNothingToTake(slots, level, hopper, pos.above());
        }
        return slots;
    }

    /** Adds pos if there is no container, or if each of its slots holds a full stack. */
    private static long addIfNothingFits(final long slots, final ServerLevel level, final HopperBlockEntity hopper, final BlockPos pos) {
        final LevelChunk chunk = chunkAt(level, pos);
        if (chunk == null) {
            return -1L;
        }
        final BlockState state = chunk.getBlockState(pos);
        final BlockEntity container = containerAt(chunk, pos, state);
        if (container == null) {
            final boolean ignoresEntities = level.paperConfig().hopper.ignoreOccludingBlocks && state.getBukkitMaterial().isOccluding();
            return ignoresEntities || noEntities(level, Container.class, new AABB(pos)) ? add(slots, pos) : -1L;
        }
        final Direction side = hopper.weft$facing().getOpposite();
        if (!isFull((Container)container, side)) {
            return -1L;
        }
        final BlockPos otherPos = otherHalf(pos, state);
        if (otherPos == null) {
            return add(slots, pos);
        }
        final BlockEntity other = otherContainer(level, otherPos, state);
        return other == null || isFull((Container)other, side) ? add(add(slots, pos), otherPos) : -1L;
    }

    /** Adds the position above the hopper if there is nothing to take from a container, a minecart or the ground. */
    private static long addIfNothingToTake(final long slots, final ServerLevel level, final HopperBlockEntity hopper, final BlockPos pos) {
        final LevelChunk chunk = chunkAt(level, pos);
        if (chunk == null) {
            return -1L;
        }
        final BlockState state = chunk.getBlockState(pos);
        final BlockEntity container = containerAt(chunk, pos, state);
        if (container == null) {
            if (!noEntities(level, Container.class, new AABB(pos))) {
                return -1L;
            }
            final boolean closed = state.isCollisionShapeFullBlock(level, pos) && !state.is(BlockTags.DOES_NOT_BLOCK_HOPPERS);
            return closed || noEntities(level, ItemEntity.class, Hopper.SUCK_AABB.move(hopper.getBlockPos())) ? add(slots, pos) : -1L;
        }
        if (!hasNothingToTake((Container)container)) {
            return -1L;
        }
        final BlockPos otherPos = otherHalf(pos, state);
        if (otherPos == null) {
            return add(slots, pos);
        }
        final BlockEntity other = otherContainer(level, otherPos, state);
        return other == null || hasNothingToTake((Container)other) ? add(add(slots, pos), otherPos) : -1L;
    }

    private static boolean isFull(final Container container, final Direction side) {
        if (container instanceof final WorldlyContainer worldly) {
            for (final int slot : worldly.getSlotsForFace(side)) {
                if (!isFullStack(container.getItem(slot))) {
                    return false;
                }
            }
            return true;
        }
        for (int slot = 0, size = container.getContainerSize(); slot < size; ++slot) {
            if (!isFullStack(container.getItem(slot))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isFullStack(final ItemStack stack) {
        return stack.getCount() >= stack.getMaxStackSize();
    }

    // an item that could be taken but does not fit counts as something to take: Paper then calls setChanged()
    private static boolean hasNothingToTake(final Container container) {
        if (container instanceof final WorldlyContainer worldly) {
            for (final int slot : worldly.getSlotsForFace(Direction.DOWN)) {
                final ItemStack stack = container.getItem(slot);
                if (!stack.isEmpty() && worldly.canTakeItemThroughFace(slot, stack, Direction.DOWN)) {
                    return false;
                }
            }
            return true;
        }
        for (int slot = 0, size = container.getContainerSize(); slot < size; ++slot) {
            if (!container.getItem(slot).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    // Level.getBlockEntity and LevelChunk.getBlockEntity may create or remove one, so this reads the map directly.
    /** Null if the block is no container. No answer for a block entity that is missing, removed or not well known. */
    @Nullable
    private static BlockEntity containerAt(final LevelChunk chunk, final BlockPos pos, final BlockState state) {
        if (state.getBlock() instanceof WorldlyContainerHolder) {
            throw WeftAbort.INSTANCE;
        }
        if (!state.hasBlockEntity()) {
            return null;
        }
        final BlockEntity blockEntity = chunk.getBlockEntities().get(pos);
        if (blockEntity == null || blockEntity.isRemoved()) {
            throw WeftAbort.INSTANCE;
        }
        if (!(blockEntity instanceof Container)) {
            return null;
        }
        if (!KNOWN.contains(blockEntity.getClass()) || !ClassInfo.isVanilla(state.getBlock().getClass()) || !blockEntity.getType().isValid(state)
            || blockEntity instanceof final RandomizableContainerBlockEntity randomizable && randomizable.lootTable != null) {
            throw WeftAbort.INSTANCE;
        }
        return blockEntity;
    }

    /** Where the other half of a double chest should be. Null if this is no half of a chest. */
    @Nullable
    private static BlockPos otherHalf(final BlockPos pos, final BlockState state) {
        return state.getBlock() instanceof ChestBlock && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE
            ? pos.relative(ChestBlock.getConnectedDirection(state)) : null;
    }

    /** The other half if both really are one chest, see DoubleBlockCombiner.combineWithNeigbour. */
    @Nullable
    private static BlockEntity otherContainer(final ServerLevel level, final BlockPos pos, final BlockState first) {
        final LevelChunk chunk = chunkAt(level, pos);
        if (chunk == null) {
            throw WeftAbort.INSTANCE;
        }
        final BlockState second = chunk.getBlockState(pos);
        if (!second.is(first.getBlock()) || second.getValue(ChestBlock.TYPE) == ChestType.SINGLE
            || second.getValue(ChestBlock.TYPE) == first.getValue(ChestBlock.TYPE)
            || second.getValue(ChestBlock.FACING) != first.getValue(ChestBlock.FACING)) {
            return null;
        }
        return containerAt(chunk, pos, second);
    }

    /**
     * No entity of the class is in any chunk section that EntityLookup.getEntities would search for this box. Where
     * entities are inside their section does not matter, so an answer stays right while they move.
     */
    private static boolean noEntities(final ServerLevel level, final Class<?> type, final AABB box) {
        final int minSection = Mth.floor(box.minY - 2.0) >> 4;
        final int maxSection = Mth.floor(box.maxY + 2.0) >> 4;
        final int maxChunkX = (Mth.floor(box.maxX) + 2) >> 4;
        final int maxChunkZ = (Mth.floor(box.maxZ) + 2) >> 4;
        for (int chunkZ = (Mth.floor(box.minZ) - 2) >> 4; chunkZ <= maxChunkZ; ++chunkZ) {
            for (int chunkX = (Mth.floor(box.minX) - 2) >> 4; chunkX <= maxChunkX; ++chunkX) {
                final ChunkEntitySlices slices = level.moonrise$getEntityLookup().getChunk(chunkX, chunkZ);
                if (slices != null && slices.weft$mayContain(type, minSection, maxSection)) {
                    return false;
                }
            }
        }
        return true;
    }

    @Nullable
    private static LevelChunk chunkAt(final ServerLevel level, final BlockPos pos) {
        return level.isOutsideBuildHeight(pos) ? null : level.weft$chunk(pos.getX() >> 4, pos.getZ() >> 4);
    }

    private static long add(final long slots, final BlockPos pos) {
        return slots << SLOT_BITS | slot(pos);
    }

    /** Never 0, which marks the end of a list of slots. Other positions with the same slot only cost an answer. */
    private static int slot(final BlockPos pos) {
        final int hash = HashCommon.mix(pos.getX() * 31 + pos.getZ() * 961 + pos.getY()) & SLOT_MASK;
        return hash == 0 ? 1 : hash;
    }
}
