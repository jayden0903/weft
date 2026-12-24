package weft.worldgen;

import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.Collection;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import weft.Switch;

/** Columns and lakes of the basalt deltas: the same questions as in Paper, but no block is asked for twice in a row and no list of blocks is searched from its start. */
public final class Deltas {

    public static final Switch SWITCH = Switch.of("gen.deltas", true);
    private static final Direction[] SIDES = {Direction.UP, Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST};

    private Deltas() {
    }

    public static Set<Block> set(final Collection<Block> blocks) {
        return new ReferenceOpenHashSet<>(blocks);
    }

    /** {@code BasaltColumnsFeature.placeColumn}. */
    public static boolean placeColumn(final LevelAccessor level, final Set<Block> not, final int sea, final BlockPos middle, final int distance, final int reach) {
        final BlockState basalt = Blocks.BASALT.defaultBlockState();
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        boolean placed = false;
        // the order of BlockPos.betweenClosed: x first
        for (int offsetZ = -reach; offsetZ <= reach; ++offsetZ) {
            for (int offsetX = -reach; offsetX <= reach; ++offsetX) {
                final int far = Math.abs(offsetX) + Math.abs(offsetZ);
                pos.set(middle.getX() + offsetX, middle.getY(), middle.getZ() + offsetZ);
                final BlockState at = level.getBlockState(pos);
                if (!(isAirOrLavaOcean(at, sea, pos.getY()) ? findSurface(level, not, sea, pos, at, far) : findAir(level, not, pos, at, far))) {
                    continue;
                }
                for (int left = distance - far / 2; left >= 0; --left) {
                    final BlockState state = level.getBlockState(pos);
                    if (isAirOrLavaOcean(state, sea, pos.getY())) {
                        level.setBlock(pos, basalt, 3);
                        placed = true;
                    } else if (!state.is(Blocks.BASALT)) {
                        break;
                    }
                    pos.move(Direction.UP);
                }
            }
        }
        return placed;
    }

    private static boolean isAirOrLavaOcean(final BlockState state, final int sea, final int y) {
        return state.isAir() || y <= sea && state.is(Blocks.LAVA);
    }

    private static boolean findSurface(final LevelAccessor level, final Set<Block> not, final int sea, final BlockPos.MutableBlockPos pos, final BlockState first, final int distance) {
        final int lowest = level.getMinY() + 1;
        BlockState at = first;
        for (int left = distance; pos.getY() > lowest && left > 0; --left) {
            final int y = pos.getY();
            final BlockState below = level.getBlockState(pos.setY(y - 1));
            if (isAirOrLavaOcean(at, sea, y) && !below.isAir() && !not.contains(below.getBlock())) {
                pos.setY(y);
                return true;
            }
            at = below;
        }
        return false;
    }

    private static boolean findAir(final LevelAccessor level, final Set<Block> not, final BlockPos.MutableBlockPos pos, final BlockState first, final int distance) {
        final int highest = level.getMaxY();
        BlockState at = first;
        for (int left = distance; pos.getY() <= highest && left > 0; --left) {
            if (not.contains(at.getBlock())) {
                return false;
            }
            if (at.isAir()) {
                return true;
            }
            at = level.getBlockState(pos.move(Direction.UP));
        }
        return false;
    }

    /** {@code DeltaFeature.isClear}. */
    public static boolean isClear(final LevelAccessor level, final Set<Block> not, final Block contents, final BlockPos pos) {
        final Block block = level.getBlockState(pos).getBlock();
        if (block == contents || not.contains(block)) {
            return false;
        }
        final BlockPos.MutableBlockPos beside = new BlockPos.MutableBlockPos();
        for (final Direction side : SIDES) {
            if (level.getBlockState(beside.setWithOffset(pos, side)).isAir() != (side == Direction.UP)) {
                return false;
            }
        }
        return true;
    }
}
