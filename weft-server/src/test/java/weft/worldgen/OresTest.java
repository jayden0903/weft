package weft.worldgen;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ca.spottedleaf.moonrise.patches.starlight.light.SWMRNibbleArray;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMapper;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockMatchTest;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import weft.world.LentSection;

/** Veins that reach into a chunk whose sections are lent to the thread that saves it: land that was there before, beside land that is being made. */
class OresTest {

    private static final double[] SPHERE = {8.0, 8.0, 8.0, 5.0};

    @BeforeAll
    static void start() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** Stone below, and above it as many other states as the palette needs for the wanted number of bits. */
    private static LevelChunkSection section(final int others) {
        final IdMapper<Holder<Biome>> biomes = new IdMapper<>();
        final Holder<Biome> biome = Holder.direct(null);
        biomes.add(biome);
        final LevelChunkSection section = new LevelChunkSection(
            new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.STONE.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES, null),
            new PalettedContainer<>(biomes, biome, PalettedContainer.Strategy.SECTION_BIOMES, null)
        );
        for (int i = 0; i < others; ++i) {
            section.setBlockState(i & 15, 15 - (i >> 8), i >> 4 & 15, Block.BLOCK_STATE_REGISTRY.byId(100 + i));
        }
        return section;
    }

    private static WorldGenRegion around(final LevelChunkSection section, final Class<? extends ChunkAccess> kind) {
        final ChunkAccess chunk = mock(kind);
        when(chunk.getSectionIndex(anyInt())).thenReturn(0);
        when(chunk.getSection(0)).thenReturn(section);
        final WorldGenRegion region = mock(WorldGenRegion.class);
        when(region.getMinY()).thenReturn(0);
        when(region.getMaxY()).thenReturn(15);
        when(region.weft$canWrite(anyInt(), anyInt())).thenReturn(true);
        when(region.getChunk(anyInt(), anyInt())).thenReturn(chunk);
        return region;
    }

    private static OreConfiguration ore(final Block in, final Block of) {
        return new OreConfiguration(List.of(OreConfiguration.target(new BlockMatchTest(in), of.defaultBlockState())), 33, 0.0F);
    }

    private static LentSection lend(final LevelChunkSection section) {
        return LentSection.of(section, new SWMRNibbleArray(), new SWMRNibbleArray());
    }

    private static BlockState[] blocks(final LevelChunkSection section) {
        final BlockState[] blocks = new BlockState[4096];
        for (int i = 0; i < blocks.length; ++i) {
            blocks[i] = section.getBlockState(i & 15, i >> 8, i >> 4 & 15);
        }
        return blocks;
    }

    private static int count(final LevelChunkSection section, final Block block) {
        return (int)Arrays.stream(blocks(section)).filter(state -> state.is(block)).count();
    }

    /** One value, 4 bits, a full palette of 4 bits that has to grow, 8 bits, and ids without a palette. */
    @Test
    void whatIsLentStaysAsItWas() {
        for (final Class<? extends ChunkAccess> kind : List.of(ImposterProtoChunk.class, ProtoChunk.class)) {
            for (final int others : new int[] {0, 5, 15, 40, 600}) {
                final LevelChunkSection section = section(others);
                final WorldGenRegion region = around(section, kind);
                for (int round = 0; round < 3; ++round) { // the second vein finds its ore in the palette already
                    final BlockState[] before = blocks(section);
                    final PalettedContainer.Data<BlockState> data = section.states.data;
                    final int entries = data.palette().getSize();
                    final long[] words = data.storage().getRaw().clone();
                    final LentSection lent = lend(section);
                    final boolean back = (round & 1) == 1;
                    assertTrue(Ores.fill(region, RandomSource.create(1L), back ? ore(Blocks.DIAMOND_ORE, Blocks.STONE) : ore(Blocks.STONE, Blocks.DIAMOND_ORE), SPHERE, 0, 0, 0, 16, 16));
                    assertEquals(back ? 0 : 552, count(section, Blocks.DIAMOND_ORE));
                    assertArrayEquals(words, data.storage().getRaw(), "words, " + others + " others, round " + round);
                    assertEquals(entries, data.palette().getSize(), "palette, " + others + " others, round " + round);
                    assertArrayEquals(before, blocks(lent.section()));
                }
            }
        }
    }

    /** The server thread lends the section again and again while a vein is being placed in it. */
    @Test
    void alsoWhileTheVeinIsPlaced() throws InterruptedException {
        final LevelChunkSection section = section(5);
        final WorldGenRegion region = around(section, ImposterProtoChunk.class);
        final AtomicBoolean end = new AtomicBoolean();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread worker = new Thread(() -> {
            try {
                while (!end.get()) {
                    Ores.fill(region, RandomSource.create(1L), ore(Blocks.STONE, Blocks.DIAMOND_ORE), SPHERE, 0, 0, 0, 16, 16);
                    Ores.fill(region, RandomSource.create(1L), ore(Blocks.DIAMOND_ORE, Blocks.STONE), SPHERE, 0, 0, 0, 16, 16);
                }
            } catch (final Throwable thr) {
                failure.set(thr);
            }
        });
        worker.start();
        int changed = 0;
        try {
            for (int i = 0; i < 100_000; ++i) {
                final long[] words = lend(section).section().states.data.storage().getRaw();
                final long[] before = words.clone();
                Thread.onSpinWait();
                changed += Arrays.equals(before, words) ? 0 : 1;
            }
        } finally {
            end.set(true);
            worker.join();
        }
        assertEquals(null, failure.get());
        assertEquals(0, changed, "of 100,000 lent sections got an ore that came later");
    }
}
