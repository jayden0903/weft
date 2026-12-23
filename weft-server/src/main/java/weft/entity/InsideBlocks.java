package weft.entity;

import java.util.Set;
import net.minecraft.advancements.CriteriaTriggers;
import net.minecraft.advancements.CriterionTrigger;
import net.minecraft.advancements.critereon.EnterBlockTrigger;
import net.minecraft.core.BlockPos;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * {@code Entity.checkInsideBlocks} tells every block around an entity that the entity is inside. Nearly all blocks do not
 * care: if that is true for all of them, the whole step has no effect and can be left out.
 */
public final class InsideBlocks {

    public static final Switch SWITCH = Switch.of("inside", true);

    private static final ClassValue<Boolean> PASSIVE = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            return ClassInfo.declaredBy(type, BlockBehaviour.class, "entityInside", BlockState.class, Level.class, BlockPos.class, Entity.class)
                && ClassInfo.declaredBy(type, BlockBehaviour.class, "getEntityInsideCollisionShape", BlockState.class, Level.class, BlockPos.class);
        }
    };

    /** Also for players, who tell their advancements about every block, and for more than one movement in a tick. */
    public static final Switch PLAYERS = Switch.of("inside.players", true);

    /** For {@code Entity.weft$passiveBlocksAsked}: no passive block does anything for the entity. */
    public static final int NONE = 0;
    /** Only water does. */
    public static final int WATER = 1;
    /** Any block can. */
    public static final int ALL = 2;

    private static final ClassValue<Boolean> PLAIN_PLAYER = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            return ClassInfo.declaredBy(type, ServerPlayer.class, "onInsideBlock", BlockState.class);
        }
    };

    private InsideBlocks() {
    }

    /** What the criteria for entered blocks ask for that the player has not met yet. */
    public static int askedBy(final ServerPlayer player) {
        if (!PLAIN_PLAYER.get(player.getClass())) {
            return ALL;
        }
        final PlayerAdvancements advancements = player.getAdvancements();
        final Set<CriterionTrigger.Listener<?>> listeners = advancements.criterionData.get(CriteriaTriggers.ENTER_BLOCK);
        if (listeners == null) {
            return NONE;
        }
        // Asked again when a listener came or went, which SimpleCriterionTrigger tells. The rest is for those who do not go that way.
        if (advancements.weft$asked < 0 || advancements.weft$askedBy != listeners || advancements.weft$askedByCount != listeners.size()) {
            advancements.weft$asked = askedBy(listeners);
            advancements.weft$askedBy = listeners;
            advancements.weft$askedByCount = listeners.size();
        } else if (Weft.VERIFY) {
            Verify.check("inside.asked", advancements.weft$asked == askedBy(listeners), player::toString);
        }
        return advancements.weft$asked == WATER && !Surroundings.SWITCH.on() ? ALL : advancements.weft$asked;
    }

    private static int askedBy(final Set<CriterionTrigger.Listener<?>> listeners) {
        int asked = NONE;
        for (final CriterionTrigger.Listener<?> listener : listeners) {
            if (!(listener.trigger() instanceof final EnterBlockTrigger.TriggerInstance trigger) || trigger.block().isEmpty()) {
                return ALL;
            }
            final Block block = trigger.block().get().value();
            if (block == Blocks.WATER) {
                asked = WATER;
            } else if (isPassive(block)) {
                return ALL;
            }
        }
        return asked;
    }

    /** After {@link #allPassive} said yes: whether none of the blocks is one of those that are asked for. */
    public static boolean noneAsked(final Entity entity, final Vec3 from, final Vec3 to, final AABB box, final int asked) {
        if (asked == WATER) {
            final double inset = 1.0E-5F;
            if (Surroundings.dryness(entity,
                Mth.floor(Math.min(box.minX + inset, box.maxX - inset)), Mth.floor(Math.min(box.minY + inset, box.maxY - inset)), Mth.floor(Math.min(box.minZ + inset, box.maxZ - inset)),
                Mth.floor(Math.max(box.minX + inset, box.maxX - inset)), Mth.floor(Math.max(box.minY + inset, box.maxY - inset)), Mth.floor(Math.max(box.minZ + inset, box.maxZ - inset))) != 1) {
                return false;
            }
        }
        if (Weft.VERIFY && entity instanceof final ServerPlayer player) {
            final Set<CriterionTrigger.Listener<?>> listeners = player.getAdvancements().criterionData.get(CriteriaTriggers.ENTER_BLOCK);
            boolean none = true;
            if (listeners != null) {
                for (final BlockPos pos : BlockGetter.boxTraverseBlocks(from, to, box.deflate(1.0E-5F))) {
                    final BlockState state = player.serverLevel().getBlockState(pos);
                    for (final CriterionTrigger.Listener<?> listener : listeners) {
                        none &= state.isAir() || !((EnterBlockTrigger.TriggerInstance) listener.trigger()).matches(state);
                    }
                }
            }
            Verify.check("inside.players", none, entity::toString);
        }
        return true;
    }

    /** Whether blocks of this class do nothing when an entity is inside. */
    public static boolean isPassive(final Block block) {
        return PASSIVE.get(block.getClass());
    }

    /** The answer of {@link #allPassive} for an entity that did not move, if nothing has changed since. */
    public static boolean isStillPassive(final Entity entity, final Vec3 from, final Vec3 to) {
        final boolean passive = Surroundings.SWITCH.on() && to == entity.position() && from.equals(to) && Surroundings.knows(entity, Surroundings.PASSIVE);
        if (passive && Weft.VERIFY) Verify.check("inside.still", allPassive(entity, from, to, entity.weft$boxAtPosition()), entity::toString);
        return passive;
    }

    /**
     * True if all blocks that {@code checkInsideBlocks} would look at for this movement are loaded, do nothing, and are
     * neither fire nor lava.
     *
     * @param box the bounding box at the end of the movement
     */
    public static boolean allPassive(final Entity entity, final Vec3 from, final Vec3 to, final AABB box) {
        // for longer movements BlockGetter.boxTraverseBlocks also returns the blocks on the way
        if (!(entity.level() instanceof ServerLevel level) || !(to.subtract(from).lengthSqr() < Mth.square(0.99999F))) {
            return false;
        }
        // the blocks of box.deflate(1.0E-5F), whose constructor swaps the sides of a box that is smaller than that
        final double inset = 1.0E-5F;
        final int minX = Mth.floor(Math.min(box.minX + inset, box.maxX - inset));
        final int minY = Mth.floor(Math.min(box.minY + inset, box.maxY - inset));
        final int minZ = Mth.floor(Math.min(box.minZ + inset, box.maxZ - inset));
        final int maxX = Mth.floor(Math.max(box.minX + inset, box.maxX - inset));
        final int maxY = Mth.floor(Math.max(box.minY + inset, box.maxY - inset));
        final int maxZ = Mth.floor(Math.max(box.minZ + inset, box.maxZ - inset));

        if (Surroundings.SWITCH.on() && Surroundings.isPassive(entity, minX, minY, minZ, maxX, maxY, maxZ)) {
            if (to == entity.position()) {
                Surroundings.remember(entity, Surroundings.PASSIVE);
            }
        } else if (!allPassive(level, minX, minY, minZ, maxX, maxY, maxZ)) {
            return false;
        }
        if (Weft.VERIFY) {
            boolean passive = true;
            for (final BlockPos pos : BlockGetter.boxTraverseBlocks(from, to, box.deflate(1.0E-5F))) {
                final BlockState state = level.getBlockState(pos);
                passive &= state.isAir() || isPassive(state.getBlock()) && !state.is(BlockTags.FIRE) && !state.is(Blocks.LAVA);
            }
            Verify.check("inside", passive, entity::toString);
        }
        return true;
    }

    private static boolean allPassive(final ServerLevel level, final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ) {
        final int minSection = level.getMinSectionY();
        for (int chunkZ = minZ >> 4; chunkZ <= maxZ >> 4; ++chunkZ) {
            for (int chunkX = minX >> 4; chunkX <= maxX >> 4; ++chunkX) {
                final LevelChunk chunk = level.weft$chunk(chunkX, chunkZ);
                if (chunk == null) {
                    return false;
                }
                final LevelChunkSection[] sections = chunk.getSections();
                final int first = Math.max((minY >> 4) - minSection, 0);
                final int last = Math.min((maxY >> 4) - minSection, sections.length - 1);
                for (int index = first; index <= last; ++index) {
                    if (sections[index].hasOnlyAir()) {
                        continue;
                    }
                    final int sectionX = chunkX << 4;
                    final int sectionY = (index + minSection) << 4;
                    final int sectionZ = chunkZ << 4;
                    if (!allPassive(sections[index],
                        Math.max(minX - sectionX, 0), Math.max(minY - sectionY, 0), Math.max(minZ - sectionZ, 0),
                        Math.min(maxX - sectionX, 15), Math.min(maxY - sectionY, 15), Math.min(maxZ - sectionZ, 15))) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean allPassive(final LevelChunkSection section, final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ) {
        for (int y = minY; y <= maxY; ++y) {
            for (int z = minZ; z <= maxZ; ++z) {
                for (int x = minX; x <= maxX; ++x) {
                    final BlockState state = section.states.get(y << 8 | z << 4 | x);
                    // the tag comes from datapacks and can change with a reload
                    if (!state.isAir() && (!state.weft$passiveInside || state.is(BlockTags.FIRE))) {
                        return false;
                    }
                }
            }
        }
        return true;
    }
}
