package weft.world;

import ca.spottedleaf.concurrentutil.util.ConcurrentUtil;
import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.common.misc.NearbyPlayers;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BaseSpawner;
import net.minecraft.world.level.block.SculkSpreader;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.entity.ClassInfo;
import weft.entity.DistanceClock;
import weft.entity.PlayerIndex;

/**
 * Most block entities have nothing to do in most ticks, and finding that out costs Paper two hash lookups, a palette
 * read and a set lookup each. {@link BlockEntity#weft$isIdle} answers the same question from the block entity's own
 * fields. Nothing is remembered between ticks, so there is no wake-up that could be missed.
 */
public final class IdleBlockEntities {

    public static final Switch SWITCH = Switch.of("blockEntityIdle", true);

    /**
     * Whether blocks tick in a chunk is asked twice per block entity, each time with a hash lookup. The chunk knows its
     * own holder. That holder is the one in the table: it only leaves the table once its status is INACCESSIBLE.
     */
    public static final Switch GATE = Switch.of("blockEntityGate", true);

    static final Switch FAR = Switch.of("spawnerfar", true);

    /**
     * One tick in 16 every block entity takes Paper's path. That path also removes a block entity whose block is gone,
     * which only code that writes into chunk sections directly can cause.
     */
    public static final int FULL_TICK_MASK = 15;

    private IdleBlockEntities() {
    }

    /** Plugins subclass block entities and blocks and bring their own tickers. {@code weft$isIdle} knows nothing about those. */
    public static boolean canBeIdle(final BlockEntity blockEntity, final BlockEntityTicker<?> ticker) {
        return SWITCH.enabled()
            && ClassInfo.isVanilla(blockEntity.getClass())
            && ClassInfo.isVanilla(blockEntity.getBlockState().getBlock().getClass())
            && ClassInfo.isVanilla(ticker.getClass());
    }

    /** True only if every player of the world is more than 48 blocks away from every block of the chunk. */
    public static boolean noPlayerWithin48(final ServerLevel level, final LevelChunk chunk) {
        final NearbyPlayers nearbyPlayers = level.moonrise$getNearbyPlayers();
        // a plugin may have put a player into the list that Paper searches, but not into the world
        if (nearbyPlayers.weft$trackedPlayers() != level.players().size()) {
            return false;
        }
        // the map of the chunks near players is small and in use all the time, unlike the holder of a chunk far from everybody
        final ReferenceList<ServerPlayer> players = nearbyPlayers.getPlayersByChunk(chunk.locX, chunk.locZ, NearbyPlayers.NearbyMapType.GENERAL_REALLY_SMALL);
        return players == null || players.size() == 0;
    }

    /**
     * Whether no player is within the range of this spawner, which is at most 48 blocks. If the closest one is farther away than that,
     * the spawner keeps until when that is certain, so it does not have to look into the map of the players.
     */
    public static boolean isFarFromPlayers(final ServerLevel level, final LevelChunk chunk, final BlockPos pos, final BaseSpawner spawner) {
        final PlayerIndex.Slots slots = FAR.on() ? level.weft$playerSlots(null) : null;
        if (slots != null && slots.clock().now() < spawner.weft$farUntil) {
            if (Weft.VERIFY) {
                final double left = spawner.weft$farUntil - slots.clock().now();
                Verify.check("spawnerfar", distance(slots, pos) >= left + 48.0, () -> "a player is " + distance(slots, pos) + " away from " + pos + ", not " + (left + 48.0));
            }
            return true;
        }
        if (!noPlayerWithin48(level, chunk)) {
            return false;
        }
        if (slots != null) {
            spawner.weft$farUntil = slots.clock().start() + Math.min(distance(slots, pos), DistanceClock.RESET) - 48.0 - DistanceClock.SLACK;
        }
        return true;
    }

    /** From the middle of the block to the closest player. */
    private static double distance(final PlayerIndex.Slots slots, final BlockPos pos) {
        final double x = pos.getX() + 0.5;
        final double y = pos.getY() + 0.5;
        final double z = pos.getZ() + 0.5;
        return slots.distanceToBox(x, y, z, x, y, z);
    }

    /** Only for {@link #verify}. */
    private static final class ChunkState {
        private static final VarHandle UNSAVED = ConcurrentUtil.getVarHandle(ChunkAccess.class, "unsaved", boolean.class);
    }

    private static int verified;

    /** Ticks a block entity that called itself idle and checks that nothing happened. */
    public static void verify(final ServerLevel level, final TickingBlockEntity ticker) {
        final BlockPos pos = ticker.getPos();
        final LevelChunk chunk = level.weft$chunk(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null || !level.shouldTickBlocksAt(pos)) {
            return;
        }
        final boolean compareFields = (++verified & 7) == 0;
        final BlockEntity blockEntity = ticker.weft$blockEntity();
        final List<Object> before = compareFields ? fields(blockEntity, level.random) : null;
        // Both Level.setBlock and BlockEntity.setChanged mark the chunk. isUnsaved() is also true while the chunk has scheduled ticks.
        final boolean unsaved = (boolean) ChunkState.UNSAVED.getAndSet(chunk, false);
        ticker.tick();
        final boolean written = (boolean) ChunkState.UNSAVED.get(chunk);
        ChunkState.UNSAVED.set(chunk, unsaved || written);
        Verify.check("block_entity_idle", !written && !ticker.isRemoved(), () -> "changed the world: " + ticker);
        if (compareFields) {
            final List<Object> after = fields(blockEntity, level.random);
            Verify.check("block_entity_idle_fields", before.equals(after), () -> ticker + "\n" + before + "\n" + after);
        }
    }

    /** All values that belong to a block entity, also those that are not saved, and the state of the random source. */
    private static List<Object> fields(final BlockEntity blockEntity, final RandomSource random) {
        final List<Object> values = new ArrayList<>();
        final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        collect(blockEntity, values, seen);
        collect(random, values, seen);
        return values;
    }

    private static void collect(final Object object, final List<Object> values, final Set<Object> seen) {
        switch (object) {
            case null -> values.add("null");
            case final Number number -> values.add(number);
            case final Boolean flag -> values.add(flag);
            case final Enum<?> constant -> values.add(constant);
            case final ItemStack stack -> values.add(ItemStack.hashItemAndComponents(stack) * 31 + stack.getCount());
            case final Optional<?> optional -> collect(optional.orElse(null), values, seen);
            case final Collection<?> collection -> collection.forEach(element -> collect(element, values, seen));
            default -> {
                if (object.getClass().isArray()) {
                    for (int i = 0; i < Array.getLength(object); i++) {
                        collect(Array.get(object, i), values, seen);
                    }
                } else if (!isPart(object)) {
                    values.add(System.identityHashCode(object));
                } else if (seen.add(object)) {
                    for (Class<?> type = object.getClass(); type != Object.class; type = type.getSuperclass()) {
                        for (final Field field : type.getDeclaredFields()) {
                            if (!Modifier.isStatic(field.getModifiers())) {
                                try {
                                    field.setAccessible(true);
                                    collect(field.get(object), values, seen);
                                } catch (final IllegalAccessException ex) {
                                    throw new AssertionError(ex);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /** Whether to look into the object. Everything else is immutable or not the block entity's own. */
    private static boolean isPart(final Object object) {
        final String name = object.getClass().getPackageName();
        return object instanceof BaseSpawner || object instanceof RandomSource
            || object.getClass().getName().startsWith(SculkSpreader.class.getName())
            || object.getClass().getName().startsWith("net.minecraft.world.item.JukeboxSongPlayer")
            || name.startsWith("net.minecraft.world.level.block.entity") && !(object instanceof BlockEntityType<?>)
            || name.equals("net.minecraft.world.level.gameevent.vibrations");
    }
}
