package weft.worldgen;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlackstoneReplaceProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockAgeProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockIgnoreProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockRotProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.GravityProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.JigsawReplacementProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.LavaSubmergedBlockProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.NopProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.ProtectedBlockProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.RuleProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The blocks of a building that lie in the chunk being built. A building is placed once per chunk it reaches into, and Paper works out all of its blocks each time, only to
 * drop those that are in other chunks. The blocks are independent of each other: the random numbers of a rule come from the place of the block.
 */
public final class Templates {

    public static final Switch SWITCH = Switch.of("gen.templates", true);

    /** They look at one block at a time and move it up and down at most. */
    private static final Set<Class<?>> KNOWN = Set.of(BlackstoneReplaceProcessor.class, BlockAgeProcessor.class, BlockIgnoreProcessor.class, BlockRotProcessor.class, GravityProcessor.class,
        JigsawReplacementProcessor.class, LavaSubmergedBlockProcessor.class, NopProcessor.class, ProtectedBlockProcessor.class, RuleProcessor.class);

    private Templates() {
    }

    /** What {@link StructureTemplate#processBlockInfos} finds, without blocks beside the box of the settings. */
    public static List<StructureBlockInfo> process(
        final ServerLevelAccessor level, final BlockPos offset, final BlockPos pos, final StructurePlaceSettings settings, final List<StructureBlockInfo> blocks
    ) {
        final BoundingBox box = settings.getBoundingBox();
        final List<StructureProcessor> processors = settings.getProcessors();
        if (!SWITCH.on() || box == null || settings.weft$sharesRandom() || !known(processors)) {
            return StructureTemplate.processBlockInfos(level, offset, pos, settings, blocks);
        }
        final BlockPos origin = StructureTemplate.calculateRelativePosition(settings, BlockPos.ZERO).offset(offset);
        final BlockPos alongX = StructureTemplate.calculateRelativePosition(settings, new BlockPos(1, 0, 0)).offset(offset).subtract(origin);
        final BlockPos alongZ = StructureTemplate.calculateRelativePosition(settings, new BlockPos(0, 0, 1)).offset(offset).subtract(origin);
        final List<StructureBlockInfo> inside = new ArrayList<>();
        final int count = processors.size();
        final WorldGenRegion region = level instanceof WorldGenRegion near ? near : null;
        final Heightmap.Types[] heights = region != null ? heights(processors) : null;
        for (int i = 0, size = blocks.size(); i < size; ++i) {
            final StructureBlockInfo block = blocks.get(i);
            final BlockPos at = block.pos();
            final int x = origin.getX() + at.getX() * alongX.getX() + at.getZ() * alongZ.getX();
            final int z = origin.getZ() + at.getX() * alongX.getZ() + at.getZ() * alongZ.getZ();
            if ((x < box.minX() || x > box.maxX() || z < box.minZ() || z > box.maxZ()) && (heights == null || hasHeights(region, x >> 4, z >> 4, heights))) {
                continue;
            }
            StructureBlockInfo placed = new StructureBlockInfo(new BlockPos(x, origin.getY() + at.getY(), z), block.state(), block.nbt() == null ? null : block.nbt().copy());
            for (int j = 0; placed != null && j < count; ++j) {
                placed = processors.get(j).processBlock(level, offset, pos, block, placed, settings);
            }
            if (placed != null) {
                inside.add(placed);
            }
        }
        if (Weft.VERIFY) {
            final List<StructureBlockInfo> paper = new ArrayList<>(StructureTemplate.processBlockInfos(level, offset, pos, settings, blocks));
            paper.removeIf(block -> !box.isInside(block.pos()));
            final List<StructureBlockInfo> own = new ArrayList<>(inside);
            own.removeIf(block -> !box.isInside(block.pos()));
            Verify.check("gen.templates blocks", paper.equals(own), () -> offset + " in " + box + ": " + own.size() + " are " + paper.size());
        }
        return inside;
    }

    /** The heightmaps the processors ask, or null. */
    private static Heightmap.Types[] heights(final List<StructureProcessor> processors) {
        Heightmap.Types[] heights = null;
        for (int i = 0; i < processors.size(); ++i) {
            if (processors.get(i) instanceof GravityProcessor gravity) {
                heights = heights == null ? new Heightmap.Types[1] : java.util.Arrays.copyOf(heights, heights.length + 1);
                heights[heights.length - 1] = gravity.weft$heightmap();
            }
        }
        return heights;
    }

    /**
     * If not, a block there has to be worked out like in Paper: its question makes the heightmap, which stays as it is at this moment. Only chunks read from the disk lack one.
     * If features run on several threads, another one may be writing to chunks that are further away than one: what is found there depends on who comes first, so nobody asks them.
     */
    private static boolean hasHeights(final WorldGenRegion region, final int chunkX, final int chunkZ, final Heightmap.Types[] heights) {
        if (GenPipe.PARALLEL.on() && region.getCenter().getChessboardDistance(chunkX, chunkZ) > 1) {
            return true;
        }
        final ChunkAccess chunk = region.getChunk(chunkX, chunkZ);
        for (final Heightmap.Types type : heights) {
            if (!chunk.hasPrimedHeightmap(type)) {
                return false;
            }
        }
        return true;
    }

    private static boolean known(final List<StructureProcessor> processors) {
        for (int i = 0; i < processors.size(); ++i) {
            if (!KNOWN.contains(processors.get(i).getClass())) {
                return false;
            }
        }
        return true;
    }
}
