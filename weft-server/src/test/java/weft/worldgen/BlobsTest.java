package weft.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMapper;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Blobs of basalt and blackstone that reach into land that was there before: the region refuses such blocks, and the feature still says that it has found some. */
class BlobsTest {

    @BeforeAll
    static void start() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static int placed(final Class<? extends ChunkAccess> kind) {
        final IdMapper<Holder<Biome>> biomes = new IdMapper<>();
        final Holder<Biome> biome = Holder.direct(null);
        biomes.add(biome);
        final LevelChunkSection section = new LevelChunkSection(
            new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.NETHERRACK.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES, null),
            new PalettedContainer<>(biomes, biome, PalettedContainer.Strategy.SECTION_BIOMES, null)
        );
        section.recalcBlockCounts();
        final ChunkAccess chunk = mock(kind);
        when(chunk.getSection(anyInt())).thenReturn(section);
        final WorldGenRegion region = mock(WorldGenRegion.class);
        when(region.getMinY()).thenReturn(0);
        when(region.getMaxY()).thenReturn(15);
        when(region.getChunk(anyInt(), anyInt())).thenReturn(chunk);
        when(region.getChunk(any(BlockPos.class))).thenReturn(chunk);
        when(region.getBlockState(any())).thenAnswer(call -> {
            final BlockPos pos = call.getArgument(0);
            return pos.getY() < 0 || pos.getY() > 15 ? Blocks.VOID_AIR.defaultBlockState() : section.getBlockState(pos.getX() & 15, pos.getY(), pos.getZ() & 15);
        });
        assertTrue(Blobs.replace(region, new BlockPos(8, 8, 8), 4, 4, 4, Blocks.NETHERRACK, Blocks.BASALT.defaultBlockState()));
        int placed = 0;
        for (int i = 0; i < 4096; ++i) {
            placed += section.getBlockState(i & 15, i >> 8, i >> 4 & 15).is(Blocks.BASALT) ? 1 : 0;
        }
        return placed;
    }

    @Test
    void onlyNewLand() {
        assertEquals(129, placed(ProtoChunk.class)); // all blocks at most four steps away
        assertEquals(0, placed(ImposterProtoChunk.class));
    }
}
