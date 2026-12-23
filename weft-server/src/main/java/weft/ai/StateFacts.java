package weft.ai;

import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.animal.Bee;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CaveVines;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import weft.entity.Surroundings;
import weft.world.CellMasks;

/**
 * What the AI asks about a block state again and again. Everything here depends only on the state and on tags, so it is
 * computed at the first question and again after tags were bound. Immutable: any thread sees an old or a new object, never a mix.
 *
 * @param generation the {@link #tagGeneration} the facts were computed in
 * @param pathType   what {@code WalkNodeEvaluator.getPathTypeFromState} answers for the state
 * @param interest   the bits of {@link SectionInterest} the state has
 * @param rail       the state has the tag that {@code BaseRailBlock.isRail} asks for, and is a rail block
 * @param railShape  the ordinal of its {@code RailShape}, or -1 if {@code rail} is false
 */
public record StateFacts(int generation, PathType pathType, long interest, boolean rail, byte railShape) {

    /**
     * Changes after the tags of any registry entry changed: at startup, with /reload, and when a plugin binds tags itself.
     * Also with {@link #stateGeneration}.
     */
    private static volatile int tagGeneration;
    /**
     * Grows after a block state was initialized (again): a plugin can give its blocks other properties while the server runs. The
     * steps are large enough for {@code PalettedContainer.Data} to add the number of writes that are left to it.
     */
    private static volatile int stateGeneration;

    public static int tagGeneration() {
        return tagGeneration;
    }

    /** Called after each change to the tags of a registry entry. */
    public static synchronized void tagsChanged() {
        ++tagGeneration;
        Surroundings.statesChanged();
    }

    public static int stateGeneration() {
        return stateGeneration;
    }

    /** Called after each {@code BlockStateBase.initCache}. */
    public static synchronized void stateChanged() {
        stateGeneration += 2 * CellMasks.MAX_STALE_WRITES;
        ++tagGeneration;
        Surroundings.statesChanged();
    }

    public static StateFacts of(final BlockState state) {
        final StateFacts facts = state.weft$facts;
        return facts != null && facts.generation == tagGeneration ? facts : compute(state);
    }

    private static StateFacts compute(final BlockState state) {
        final int generation = tagGeneration; // before the tags are read
        final boolean rail = BaseRailBlock.isRail(state);
        final byte shape = rail ? (byte)state.getValue(((BaseRailBlock)state.getBlock()).getShapeProperty()).ordinal() : -1;
        final PathType pathType = WalkNodeEvaluator.weft$classify(state);
        final StateFacts facts = new StateFacts(generation, pathType, interest(state, pathType), rail, shape);
        state.weft$facts = facts;
        return facts;
    }

    private static long interest(final BlockState state, final PathType pathType) {
        long bits = 0L;
        if (state.isAir()) {
            bits |= SectionInterest.AIR;
        }
        if (state.is(BlockTags.BEDS)) {
            bits |= SectionInterest.BED | SectionInterest.CAT_SIT;
        }
        if (state.is(Blocks.CHEST) || state.is(Blocks.FURNACE)) {
            bits |= SectionInterest.CAT_SIT;
        }
        if (state.is(Blocks.FARMLAND)) {
            bits |= SectionInterest.FARMLAND;
        }
        if (state.is(Blocks.WATER)) {
            bits |= SectionInterest.WATER_BLOCK;
        }
        if (state.is(Blocks.LAVA)) {
            bits |= SectionInterest.LAVA_BLOCK;
        }
        if (state.is(BlockTags.SAND)) {
            bits |= SectionInterest.SAND;
        }
        if (state.is(Blocks.SWEET_BERRY_BUSH) && state.getValue(SweetBerryBushBlock.AGE) >= 2 || CaveVines.hasGlowBerries(state)) {
            bits |= SectionInterest.BERRIES;
        }
        if (state.is(BlockTags.HOGLIN_REPELLENTS)) {
            bits |= SectionInterest.HOGLIN_REPELLENT;
        }
        if (state.is(BlockTags.PIGLIN_REPELLENTS)) {
            bits |= SectionInterest.PIGLIN_REPELLENT;
        }
        if (Bee.attractsBees(state)) {
            bits |= SectionInterest.BEE_FLOWER;
        }
        if (state.is(BlockTags.RAILS)) {
            bits |= SectionInterest.RAILS;
        }
        if (state.is(Blocks.TURTLE_EGG)) {
            bits |= SectionInterest.TURTLE_EGG;
        }
        return switch (pathType) {
            case DAMAGE_OTHER, DAMAGE_FIRE, LAVA, WATER, DAMAGE_CAUTIOUS -> bits | SectionInterest.PATH_DANGER;
            default -> bits;
        };
    }
}
