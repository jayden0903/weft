package weft.ai;

import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathfindingContext;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import weft.Verify;

/**
 * How many entries of the cache of path types are dangerous to neighbours, per section. Where that is 0 and the section
 * has no dangerous block either ({@link SectionInterest#PATH_DANGER}), the search for dangerous neighbours of a path node
 * finds nothing. Sections far apart can share a counter, which only makes the answer more careful.
 */
public final class PathDanger {

    private final short[] cached = new short[1024];

    private static int index(final int sectionX, final int sectionY, final int sectionZ) {
        return (sectionX * 31 + sectionZ) * 31 + sectionY & 1023;
    }

    private static boolean dangerous(@Nullable final PathType type) {
        return type == PathType.DAMAGE_OTHER || type == PathType.DAMAGE_FIRE || type == PathType.LAVA || type == PathType.WATER
            || type == PathType.DAMAGE_CAUTIOUS;
    }

    /** An entry of the cache gave way to another. */
    public void replaced(final long oldPos, @Nullable final PathType oldType, final long newPos, @Nullable final PathType newType) {
        if (dangerous(oldType)) {
            --this.cached[index(BlockPos.getX(oldPos) >> 4, BlockPos.getY(oldPos) >> 4, BlockPos.getZ(oldPos) >> 4)];
        }
        if (dangerous(newType)) {
            ++this.cached[index(BlockPos.getX(newPos) >> 4, BlockPos.getY(newPos) >> 4, BlockPos.getZ(newPos) >> 4)];
        }
    }

    public Search search(final ServerLevel level) {
        return new Search(level);
    }

    /** For one path search, during which no block changes. The cache does change. */
    public final class Search {

        private final ServerLevel level;
        private long section = Long.MIN_VALUE; // the last one asked for
        private boolean clean;

        private Search(final ServerLevel level) {
            this.level = level;
        }

        /** True only if none of the blocks around the position is dangerous, and none is in the cache as dangerous. */
        public boolean noneAround(final int x, final int y, final int z) {
            for (int sectionX = x - 1 >> 4; sectionX <= x + 1 >> 4; ++sectionX) {
                for (int sectionZ = z - 1 >> 4; sectionZ <= z + 1 >> 4; ++sectionZ) {
                    for (int sectionY = y - 1 >> 4; sectionY <= y + 1 >> 4; ++sectionY) {
                        if (PathDanger.this.cached[index(sectionX, sectionY, sectionZ)] != 0 || !this.clean(sectionX, sectionY, sectionZ)) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }

        private boolean clean(final int sectionX, final int sectionY, final int sectionZ) {
            final long key = SectionPos.asLong(sectionX, sectionY, sectionZ);
            if (key != this.section) {
                this.section = key;
                final LevelChunk chunk = this.level.weft$chunk(sectionX, sectionZ);
                final int index = sectionY - this.level.getMinSectionY();
                // without a chunk every block is BLOCKED, outside of the world every block is air
                this.clean = chunk == null || index < 0 || index >= chunk.getSections().length
                    || (SectionInterest.mask(chunk.getSections()[index]) & SectionInterest.PATH_DANGER) == 0L;
            }
            return this.clean;
        }
    }

    /**
     * Asks the original after {@link Search#noneAround} said there is nothing. The original can still find an entry of the
     * cache that is out of date, and fills the cache as Paper does; then the blocks decide who is right.
     */
    public static PathType verify(final PathfindingContext context, final int x, final int y, final int z, final PathType type) {
        final PathType original = WalkNodeEvaluator.weft$checkNeighbourBlocks(context, x, y, z, type);
        if (original == type) {
            Verify.check("path.danger", true, String::new);
            return type;
        }
        boolean dangerous = false;
        for (final BlockPos pos : BlockPos.betweenClosed(x - 1, y - 1, z - 1, x + 1, y + 1, z + 1)) {
            final BlockState state = context.level().getBlockStateIfLoaded(pos);
            dangerous |= state != null && dangerous(WalkNodeEvaluator.weft$classify(state));
        }
        Verify.check("path.danger", !dangerous, () -> original + " at " + x + ", " + y + ", " + z);
        Verify.check("path.staleInPaper", true, String::new);
        return original;
    }
}
