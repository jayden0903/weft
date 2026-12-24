package weft.worldgen;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseChunk;
import weft.Verify;

/**
 * With -Dweft.verify: every chunk of a {@link NoiseStep} is made the usual way as well, and everything the steps after it can see is compared. The same for
 * the surface and the carvers, which begin with a copy of the chunk.
 */
public final class NoiseCheck {

    /** Always goes Paper's way. */
    public static final class Twin extends ProtoChunk {
        private boolean flow;

        /** The aquifer of a twin is new, that of the chunk still has the flag from the last block of the noise step. */
        public void prepare(final net.minecraft.world.level.levelgen.Aquifer aquifer, final int minY) {
            if (this.flow) {
                aquifer.computeSubstance(new DensityFunction.SinglePointContext(this.getPos().getMaxBlockX(), minY, this.getPos().getMaxBlockZ()), -1.0E9);
            }
        }

        Twin(final ChunkAccess chunk) {
            super(chunk.getPos(), UpgradeData.EMPTY, chunk.weft$level(), chunk.biomeRegistry, null);
        }

        private Twin(final ProtoChunk chunk, final LevelChunkSection[] sections) {
            super(
                chunk.getPos(), UpgradeData.EMPTY, sections, new net.minecraft.world.ticks.ProtoChunkTicks<>(), new net.minecraft.world.ticks.ProtoChunkTicks<>(),
                chunk.weft$level(), chunk.biomeRegistry, chunk.getBlendingData()
            );
        }
    }

    private NoiseCheck() {
    }

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true).println("[weft-verify] at the end: " + Verify.json())));
    }

    public static void compare(final ChunkAccess chunk, final int minY, final int height, final Consumer<ChunkAccess> original, final Function<ChunkAccess, NoiseChunk> noiseChunk) {
        final Twin twin = new Twin(chunk);
        original.accept(twin);
        final String blocks = blocks(chunk, twin, true);
        Verify.check("gen.noise.blocks", blocks == null, () -> chunk.getPos() + " " + blocks);
        for (final Heightmap.Types type : new Heightmap.Types[]{Heightmap.Types.OCEAN_FLOOR_WG, Heightmap.Types.WORLD_SURFACE_WG}) {
            Verify.check("gen.noise.heights", java.util.Arrays.equals(chunk.getOrCreateHeightmapUnprimed(type).getRawData(), twin.getOrCreateHeightmapUnprimed(type).getRawData()), () -> chunk.getPos() + " " + type);
        }
        for (int i = 0; i < chunk.getPostProcessing().length; ++i) {
            final int section = i;
            Verify.check("gen.noise.marks", marks(chunk, i).equals(marks(twin, i)), () -> chunk.getPos() + " section " + section + ": " + chunk.getPostProcessing()[section] + " / " + twin.getPostProcessing()[section]);
        }
        final NoiseStep.InChunk mine = chunk.weft$noise;
        final NoiseChunk theirs = noiseChunk.apply(twin);
        final int x0 = chunk.getPos().getMinBlockX();
        final int z0 = chunk.getPos().getMinBlockZ();
        for (int i = 0; i < 9; ++i) {
            final int x = x0 + i % 3 * 8;
            final int z = z0 + i / 3 * 8;
            Verify.check("gen.noise.ground", mine.preliminarySurfaceLevel(x, z) == theirs.preliminarySurfaceLevel(x, z), () -> x + " " + z);
        }
        // left behind by the last block, a carver can ask for it before it asks for a block
        Verify.check("gen.noise.flow", mine.aquifer().shouldScheduleFluidUpdate() == theirs.aquifer().shouldScheduleFluidUpdate(), () -> chunk.getPos().toString());
        for (int y = minY + 1; y < Math.min(200, minY + height); y += 3) { // carvers ask for no others, and the original has no aquifers there
            for (int i = y & 3; i < 256; i += 7) {
                final DensityFunction.SinglePointContext at = new DensityFunction.SinglePointContext(x0 + (i & 15), y, z0 + (i >> 4));
                final BlockState a = mine.aquifer().computeSubstance(at, 0.0);
                final BlockState b = theirs.aquifer().computeSubstance(at, 0.0);
                Verify.check("gen.noise.aquifer", a == b && mine.aquifer().shouldScheduleFluidUpdate() == theirs.aquifer().shouldScheduleFluidUpdate(), () -> at + ": " + a + " / " + b);
            }
        }
        mine.done();
    }

    /** The chunk as it is before a step. */
    public static Twin copy(final ProtoChunk chunk) {
        final LevelChunkSection[] sections = new LevelChunkSection[chunk.getSections().length];
        for (int i = 0; i < sections.length; ++i) {
            final LevelChunkSection from = chunk.getSection(i);
            // the copy of a palette with one value still grows the container that it is from, so the first new block would be lost
            sections[i] = from.states.data.palette().getSize() == 1 ? new LevelChunkSection(from.states.recreate(), from.getBiomes().copy()) : from.copy();
            sections[i].moonrise$getTickingBlockList().clear();
            for (int j = 0; j < from.moonrise$getTickingBlockList().size(); ++j) {
                sections[i].moonrise$getTickingBlockList().add(from.moonrise$getTickingBlockList().getRaw(j));
            }
        }
        final Twin twin = new Twin(chunk, sections);
        twin.flow = chunk.weft$noise != null && chunk.weft$noise.aquifer() != null && chunk.weft$noise.aquifer().shouldScheduleFluidUpdate();
        twin.setBelowZeroRetrogen(chunk.getBelowZeroRetrogen());
        twin.setPersistedStatus(chunk.getPersistedStatus());
        for (final java.util.Map.Entry<Heightmap.Types, Heightmap> heights : chunk.getHeightmaps()) {
            twin.setHeightmap(heights.getKey(), heights.getValue().getRawData().clone());
        }
        for (int i = 0; i < chunk.getPostProcessing().length; ++i) {
            if (chunk.getPostProcessing()[i] != null) {
                ChunkAccess.getOrCreateOffsetList(twin.getPostProcessing(), i).addAll(chunk.getPostProcessing()[i]);
            }
        }
        if (chunk.getCarvingMask() != null) {
            twin.setCarvingMask(chunk.getCarvingMask().weft$copy());
        }
        return twin;
    }

    /**
     * After a step that the twin went Paper's way.
     *
     * @param palettes whether the entries of the palettes have to be in the same order too. Nobody can see it: the order changes when a chunk is saved
     */
    public static void compare(final String step, final ProtoChunk chunk, final Twin twin, final boolean palettes) {
        final String blocks = blocks(chunk, twin, palettes);
        Verify.check(step + ".blocks", blocks == null, () -> chunk.getPos() + " " + blocks);
        for (final java.util.Map.Entry<Heightmap.Types, Heightmap> heights : twin.getHeightmaps()) {
            Verify.check(
                step + ".heights", chunk.hasPrimedHeightmap(heights.getKey()) && java.util.Arrays.equals(chunk.getOrCreateHeightmapUnprimed(heights.getKey()).getRawData(), heights.getValue().getRawData()),
                () -> chunk.getPos() + " " + heights.getKey()
            );
        }
        for (int i = 0; i < chunk.getPostProcessing().length; ++i) {
            final int section = i;
            Verify.check(step + ".marks", marks(chunk, i).equals(marks(twin, i)), () -> chunk.getPos() + " section " + section + ": " + chunk.getPostProcessing()[section] + " / " + twin.getPostProcessing()[section]);
        }
        if (twin.getCarvingMask() != null) {
            Verify.check(step + ".mask", chunk.getCarvingMask() != null && java.util.Arrays.equals(chunk.getCarvingMask().toArray(), twin.getCarvingMask().toArray()), () -> chunk.getPos().toString());
        }
    }

    private static String blocks(final ChunkAccess chunk, final ChunkAccess twin, final boolean palettes) {
        for (int i = 0; i < chunk.getSections().length; ++i) {
            final LevelChunkSection a = chunk.getSection(i);
            final LevelChunkSection b = twin.getSection(i);
            for (int j = 0; j < 4096; ++j) {
                final BlockState first = a.states.get(j);
                final BlockState second = b.states.get(j);
                if (first != second) {
                    return "block " + (j & 15) + " " + ((i << 4) + (j >> 8) + chunk.getMinY()) + " " + (j >> 4 & 15) + ": " + first + " / " + second;
                }
            }
            if (a.weft$nonEmptyBlocks() != b.weft$nonEmptyBlocks() || a.isRandomlyTickingBlocks() != b.isRandomlyTickingBlocks() || a.isRandomlyTickingFluids() != b.isRandomlyTickingFluids()) {
                return "counts of section " + i;
            }
            final List<Short> ticking = ticking(a);
            if (!ticking.equals(ticking(b))) {
                return "list of ticking blocks of section " + i;
            }
            if (!palettes) {
                continue;
            }
            // palette and storage as they are sent to players
            if (!java.util.Arrays.equals(a.states.data.storage().getRaw(), b.states.data.storage().getRaw()) || a.states.data.palette().getSize() != b.states.data.palette().getSize()) {
                return "storage of section " + i;
            }
            for (int j = 0; j < a.states.data.palette().getSize(); ++j) {
                if (a.states.data.storage().getBits() <= 8 && a.states.data.palette().valueFor(j) != b.states.data.palette().valueFor(j)) {
                    return "palette of section " + i;
                }
            }
        }
        return null;
    }

    private static List<Short> marks(final ChunkAccess chunk, final int section) {
        final List<Short> marks = chunk.getPostProcessing()[section];
        return marks == null ? List.of() : marks; // a chunk from disk has empty lists
    }

    private static List<Short> ticking(final LevelChunkSection section) {
        final List<Short> list = new ArrayList<>();
        for (int i = 0; i < section.moonrise$getTickingBlockList().size(); ++i) {
            list.add(section.moonrise$getTickingBlockList().getRaw(i));
        }
        return list;
    }
}
