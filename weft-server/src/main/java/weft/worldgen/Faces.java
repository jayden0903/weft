package weft.worldgen;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.tags.BlockTags;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * Sculk, its veins and glow lichen spread over the faces of blocks. The original goes through streams in streams and asks the same few blocks for their shapes again and again;
 * a patch of sculk alone was a tenth of the time of a chunk. Here the faces of a block state are one number, and a face is asked for in the cheapest order. Asking a chunk that
 * is being built has no side effects, so the order does not matter there; in a world that runs only the streams are gone.
 */
public final class Faces {

    public static final Switch SWITCH = Switch.of("gen.sculk", true);

    private static final Direction[] DIRECTIONS = Direction.values();
    private static final int ASKED = 1 << 30;
    private static final int SHAPE_KNOWN = 1 << 29;
    private static final int ATTACH = 8;

    private Faces() {
    }

    /** Bits 0 to 5: the faces of a vein or lichen; bits 8 to 13: whether one can sit on it if it looks into that direction from there. Never 0. */
    public static int describe(final BlockState state, final boolean fixedShape) {
        int faces = ASKED;
        for (final Direction direction : DIRECTIONS) {
            if (state.getValueOrElse(MultifaceBlock.getFaceProperty(direction), Boolean.FALSE)) {
                faces |= 1 << direction.ordinal();
            }
        }
        if (fixedShape && weft.entity.ClassInfo.isVanilla(state.getBlock().getClass())) {
            faces |= SHAPE_KNOWN;
            for (final Direction direction : DIRECTIONS) {
                if (attaches(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO, state, direction)) {
                    faces |= 1 << ATTACH + direction.ordinal();
                }
            }
        }
        return faces;
    }

    private static boolean attaches(final BlockGetter level, final BlockPos pos, final BlockState state, final Direction direction) {
        return Block.isFaceFull(state.getBlockSupportShape(level, pos), direction.getOpposite()) || Block.isFaceFull(state.getCollisionShape(level, pos), direction.getOpposite());
    }

    public static boolean has(final BlockState state, final Direction direction) {
        return (state.weft$faces() >>> direction.ordinal() & 1) != 0;
    }

    /** {@link MultifaceBlock#canAttachTo(BlockGetter, Direction, BlockPos, BlockState)} */
    public static boolean canAttach(final BlockGetter level, final BlockPos pos, final BlockState state, final Direction direction) {
        final int faces = state.weft$faces();
        if ((faces & SHAPE_KNOWN) == 0) {
            return attaches(level, pos, state, direction);
        }
        final boolean can = (faces >>> ATTACH + direction.ordinal() & 1) != 0;
        if (Weft.VERIFY) {
            Verify.check("gen.sculk attach", can == attaches(level, pos, state, direction), () -> state + " at " + pos + " " + direction);
        }
        return can;
    }

    /** The 3 x 3 x 3 blocks around a source of veins, each asked for once until one of them changes. */
    public static final class Around {

        private final WorldGenRegion level;
        private final BlockPos from;
        private final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        private final BlockState[] states = new BlockState[27];

        public Around(final WorldGenRegion level, final BlockPos from) {
            this.level = level;
            this.from = from.immutable();
        }

        public void changed() {
            java.util.Arrays.fill(this.states, null);
        }

        private BlockState at(final int x, final int y, final int z) {
            final int index = x + 1 + (y + 1) * 3 + (z + 1) * 9;
            BlockState state = this.states[index];
            if (state == null) {
                this.states[index] = state = this.level.getBlockState(this.at.setWithOffset(this.from, x, y, z));
            }
            return state;
        }

        /**
         * Whether a sculk vein may grow at a place next to the source, looking at {@code face}.
         *
         * @param corner whether the place is around a corner from the source
         */
        public boolean fits(final int x, final int y, final int z, final Direction face, final boolean corner) {
            final BlockState state = this.at(x, y, z);
            if (!state.canBeReplaced() && !state.isAir() && !state.is(Blocks.SCULK_VEIN)) { // water can be replaced; the usual answer: there is stone
                return false;
            }
            if (state.is(Blocks.SCULK_VEIN) && has(state, face)) {
                return false;
            }
            final BlockState wall = this.at(x + face.getStepX(), y + face.getStepY(), z + face.getStepZ());
            this.at.setWithOffset(this.from, x + face.getStepX(), y + face.getStepY(), z + face.getStepZ());
            if (!canAttach(this.level, this.at, wall, face) || wall.is(Blocks.SCULK) || wall.is(Blocks.SCULK_CATALYST) || wall.is(Blocks.MOVING_PISTON)) {
                return false;
            }
            if (corner) {
                final BlockState edge = this.at(-face.getStepX(), -face.getStepY(), -face.getStepZ());
                if (edge.isFaceSturdy(this.level, this.at.setWithOffset(this.from, -face.getStepX(), -face.getStepY(), -face.getStepZ()), face)) {
                    return false;
                }
            }
            final FluidState fluid = state.getFluidState();
            return (fluid.isEmpty() || fluid.is(Fluids.WATER)) && !state.is(BlockTags.FIRE);
        }
    }
}
