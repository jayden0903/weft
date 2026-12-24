package weft.worldgen;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LightEngine;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * Blobs of basalt and blackstone: one kind of block takes the place of another one inside an octahedron. Paper goes outwards from the middle and sets every block through the
 * chunk. Nothing in there depends on the order, so this goes through the sections row by row, and nothing but the section has to know about the new block if both blocks are the
 * same to the heightmaps, the light and the points of interest.
 */
public final class Blobs {

    public static final Switch SWITCH = Switch.of("gen.blobs", true);
    private static final Heightmap.Types[] MAPS = Heightmap.Types.values();

    private final WorldGenRegion region;
    private final Block target;
    private final BlockState state;
    private BlockState asked; // the last block that was looked at, and whether the new one is the same to everything but the section
    private boolean alike;
    private boolean found;
    private boolean finished; // the chunk was there before, and the region writes nothing into it

    private Blobs(final WorldGenRegion region, final Block target, final BlockState state) {
        this.region = region;
        this.target = target;
        this.state = state;
    }

    /** Whether all of the blob is in chunks that may be written, as it is unless a datapack moves it far away. */
    public static boolean fits(final WorldGenRegion region, final BlockPos middle, final int sizeX, final int sizeZ, final Block target) {
        return target != Blocks.AIR && target != Blocks.VOID_AIR && target != Blocks.CAVE_AIR
            && region.weft$canWrite(middle.getX() - sizeX >> 4, middle.getZ() - sizeZ >> 4) && region.weft$canWrite(middle.getX() + sizeX >> 4, middle.getZ() + sizeZ >> 4)
            && region.weft$canWrite(middle.getX() - sizeX >> 4, middle.getZ() + sizeZ >> 4) && region.weft$canWrite(middle.getX() + sizeX >> 4, middle.getZ() - sizeZ >> 4);
    }

    /** True if there was a block to replace. */
    public static boolean replace(final WorldGenRegion region, final BlockPos middle, final int sizeX, final int sizeY, final int sizeZ, final Block target, final BlockState state) {
        if (Weft.VERIFY) {
            return verify(region, middle.immutable(), sizeX, sizeY, sizeZ, target, state);
        }
        return new Blobs(region, target, state).fill(middle, sizeX, sizeY, sizeZ);
    }

    /** Every block that Paper would have replaced, and no other one, is a new one afterwards. */
    private static boolean verify(final WorldGenRegion region, final BlockPos middle, final int sizeX, final int sizeY, final int sizeZ, final Block target, final BlockState state) {
        final Map<BlockPos, BlockState> expected = new HashMap<>();
        boolean paper = false;
        for (final BlockPos pos : BlockPos.withinManhattan(middle, sizeX + 1, sizeY + 1, sizeZ + 1)) {
            final BlockState before = region.getBlockState(pos);
            final boolean inside = Math.abs(pos.getX() - middle.getX()) <= sizeX && Math.abs(pos.getY() - middle.getY()) <= sizeY && Math.abs(pos.getZ() - middle.getZ()) <= sizeZ
                && pos.distManhattan(middle) <= Math.max(sizeX, Math.max(sizeY, sizeZ));
            paper |= inside && before.is(target);
            expected.put(pos.immutable(), inside && before.is(target) && !(region.getChunk(pos) instanceof ImposterProtoChunk) ? state : before);
        }
        final boolean own = new Blobs(region, target, state).fill(middle, sizeX, sizeY, sizeZ);
        boolean same = own == paper;
        for (final Map.Entry<BlockPos, BlockState> entry : expected.entrySet()) {
            same &= region.getBlockState(entry.getKey()) == entry.getValue();
        }
        Verify.check("gen.blobs blocks", same, () -> middle + " " + sizeX + " " + sizeY + " " + sizeZ);
        return own;
    }

    private boolean fill(final BlockPos middle, final int sizeX, final int sizeY, final int sizeZ) {
        final WorldGenRegion region = this.region;
        final Block target = this.target;
        final int far = Math.max(sizeX, Math.max(sizeY, sizeZ));
        final int minX = middle.getX() - sizeX;
        final int maxX = middle.getX() + sizeX;
        final int minZ = middle.getZ() - sizeZ;
        final int maxZ = middle.getZ() + sizeZ;
        final int minY = Math.max(middle.getY() - sizeY, region.getMinY());
        final int maxY = Math.min(middle.getY() + sizeY, region.getMaxY());
        for (int chunkX = minX >> 4; chunkX <= maxX >> 4; ++chunkX) {
            for (int chunkZ = minZ >> 4; chunkZ <= maxZ >> 4; ++chunkZ) {
                final ChunkAccess chunk = region.getChunk(chunkX, chunkZ);
                this.finished = chunk instanceof ImposterProtoChunk;
                for (int sectionY = minY >> 4; sectionY <= maxY >> 4; ++sectionY) {
                    final LevelChunkSection section = chunk.getSection(chunk.getSectionIndexFromSectionY(sectionY));
                    if (section.hasOnlyAir() || !section.maybeHas(block -> block.is(target))) {
                        continue;
                    }
                    for (int y = Math.max(minY, sectionY << 4); y <= Math.min(maxY, sectionY << 4 | 15); ++y) {
                        for (int z = Math.max(minZ, chunkZ << 4); z <= Math.min(maxZ, chunkZ << 4 | 15); ++z) {
                            final int left = far - Math.abs(y - middle.getY()) - Math.abs(z - middle.getZ());
                            this.row(chunk, section, Math.max(Math.max(minX, middle.getX() - left), chunkX << 4), Math.min(Math.min(maxX, middle.getX() + left), chunkX << 4 | 15), y, z);
                        }
                    }
                }
            }
        }
        return this.found;
    }

    private void row(final ChunkAccess chunk, final LevelChunkSection section, final int from, final int to, final int y, final int z) {
        for (int x = from; x <= to; ++x) {
            final BlockState before = section.getBlockState(x & 15, y & 15, z & 15);
            if (before != this.asked) {
                this.asked = before;
                this.alike = before.is(this.target) && this.alike(before, new BlockPos(x, y, z));
            }
            if (this.alike && !this.finished) {
                section.setBlockState(x & 15, y & 15, z & 15, this.state, false);
                this.found = true;
            } else if (before.is(this.target)) {
                this.region.setBlock(new BlockPos(x, y, z), this.state, 3);
                this.found = true;
            }
        }
    }

    private boolean alike(final BlockState before, final BlockPos pos) {
        final BlockState after = this.state;
        if (after.isAir() || before.hasBlockEntity() || after.hasBlockEntity() || before.weft$hasPoi() || after.weft$hasPoi() || after.hasPostProcess(this.region, pos)
            || LightEngine.hasDifferentLightProperties(before, after)) {
            return false;
        }
        for (final Heightmap.Types map : MAPS) {
            if (map.isOpaque().test(before) != map.isOpaque().test(after)) {
                return false;
            }
        }
        return true;
    }
}
