package weft.save;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.patches.starlight.light.SWMRNibbleArray;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMapper;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import weft.world.LentSection;

/** A section knows whether anybody has written into it since it was read, on whichever way, also if its data is lent or shared with others. */
class UnchangedTest {

    private static final BlockState STONE = Blocks.STONE.defaultBlockState(), GOLD = Blocks.GOLD_BLOCK.defaultBlockState();
    private static final Holder<Biome> PLAINS = Holder.direct(null), DESERT = Holder.direct(null);

    @BeforeAll
    static void start() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static LevelChunkSection read(final int states) {
        final IdMapper<Holder<Biome>> biomes = new IdMapper<>();
        biomes.add(PLAINS);
        biomes.add(DESERT);
        final LevelChunkSection section = new LevelChunkSection(
            new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, STONE, PalettedContainer.Strategy.SECTION_STATES, null),
            new PalettedContainer<>(biomes, PLAINS, PalettedContainer.Strategy.SECTION_BIOMES, null)
        );
        for (int i = 1; i < states; ++i) {
            section.setBlockState(i & 15, 15 - (i >> 8), i >> 4 & 15, Block.BLOCK_STATE_REGISTRY.byId(100 + i));
        }
        section.weft$markAsRead();
        return section;
    }

    @Test
    void everyWayToWrite() {
        final List<Consumer<LevelChunkSection>> ways = List.of(
            section -> section.setBlockState(1, 2, 3, GOLD, false),
            section -> section.setBlockState(1, 2, 3, GOLD, true),
            section -> section.states.set(1, 2, 3, GOLD),
            section -> section.states.getAndSetUnchecked(1, 2, 3, GOLD),
            section -> section.states.weft$setId(2 << 8 | 3 << 4 | 1, section.states.weft$idFor(GOLD), GOLD)
        );
        for (final int states : new int[] {1, 5, 16, 40, 600}) {
            for (final Consumer<LevelChunkSection> way : ways) {
                for (final boolean lent : new boolean[] {false, true}) {
                    final LevelChunkSection section = read(states), twin = read(states);
                    final LentSection saved = lent ? LentSection.of(section, new SWMRNibbleArray(), new SWMRNibbleArray()) : null;
                    for (int i = 0; i < 4096; ++i) {
                        section.getBlockState(i & 15, i >> 8, i >> 4 & 15);
                    }
                    section.copy();
                    section.maybeHas(state -> state.is(Blocks.STONE));
                    assertTrue(section.weft$isAsRead());
                    way.accept(section);
                    assertFalse(section.weft$isAsRead(), states + " states");
                    assertEquals(GOLD, section.getBlockState(1, 2, 3));
                    assertTrue(twin.weft$isAsRead());
                    assertEquals(STONE, twin.getBlockState(1, 2, 3));
                    if (saved != null) {
                        assertEquals(STONE, saved.section().getBlockState(1, 2, 3));
                    }
                }
            }
        }
    }

    @Test
    void biomesAndPackets() {
        final LevelChunkSection section = read(5);
        section.setBiome(1, 1, 1, DESERT);
        assertFalse(section.weft$isAsRead());
        final LevelChunkSection other = read(5);
        final FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        read(600).states.write(buffer, null, 0);
        other.states.read(buffer);
        assertFalse(other.weft$isAsRead());
    }
}
