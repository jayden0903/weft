package weft.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class SectionMasksTest {

    private static final BlockState[] KINDS = new BlockState[4];

    @BeforeAll
    static void start() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        KINDS[0] = Blocks.STONE.defaultBlockState();
        KINDS[1] = Blocks.WATER.defaultBlockState();
        KINDS[2] = Blocks.AIR.defaultBlockState();
        KINDS[3] = Blocks.OAK_FENCE.defaultBlockState();
        // facts that the server finds out when its tags are there
        for (final BlockState state : Block.BLOCK_STATE_REGISTRY) {
            state.weft$alwaysConductor = state == KINDS[0];
        }
    }

    private static PalettedContainer<BlockState> container(final BlockState state) {
        return new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, state, PalettedContainer.Strategy.SECTION_STATES, null);
    }

    /** The masks may say less than the blocks, but never something wrong. */
    private static void check(final PalettedContainer<BlockState> container) {
        final CellMasks real = CellMasks.scan(container.data.palette(), container.data.storage());
        assertEquals(0L, real.fluidCells() & ~container.weft$fluidCells(), "a fluid that the masks do not know");
        assertEquals(0L, container.weft$solidQuarts() & ~real.solidQuarts(), "a solid cell that is not");
    }

    @Test
    void oneBlock() {
        for (final BlockState state : KINDS) {
            final PalettedContainer<BlockState> container = container(state);
            assertEquals(state == KINDS[1] ? ~0L : 0L, container.weft$fluidCells());
            assertEquals(state == KINDS[0] ? ~0L : 0L, container.weft$solidQuarts());
        }
    }

    @Test
    void writes() {
        final Random random = new Random(3);
        for (int round = 0; round < 40; ++round) {
            final PalettedContainer<BlockState> container = container(KINDS[round & 3]);
            check(container);
            for (int i = 0; i < 300; ++i) {
                final BlockState state = random.nextInt(9) == 0 ? Block.BLOCK_STATE_REGISTRY.byId(random.nextInt(3000)) : KINDS[random.nextInt(4)];
                final int x = random.nextInt(16), y = random.nextInt(16), z = random.nextInt(16);
                if ((i & 1) == 0) {
                    container.set(x, y, z, state);
                } else {
                    container.getAndSet(x, y, z, state);
                }
                if ((i & 7) == 0) {
                    check(container);
                }
            }
        }
    }

    /** A plugin gives a container other data. Nothing of the old blocks may be known then. */
    @Test
    void otherData() {
        final PalettedContainer<BlockState> stone = container(KINDS[0]);
        stone.set(1, 1, 1, KINDS[2]);
        check(stone);
        final PalettedContainer<BlockState> water = container(KINDS[1]);
        water.set(1, 1, 1, KINDS[2]);
        stone.data = water.data;
        check(stone);
        stone.data = container(KINDS[1]).data;
        assertEquals(~0L, stone.weft$fluidCells());
    }

    /** Containers with one block share it. What one of them becomes is nothing to the others. */
    @Test
    void containersOfTheSameBlockAreSeparate() {
        final PalettedContainer<BlockState> first = container(KINDS[0]);
        final PalettedContainer<BlockState> second = container(KINDS[0]);
        final PalettedContainer<BlockState> copy = first.copy();
        first.set(3, 4, 5, KINDS[1]);
        copy.getAndSet(6, 6, 6, KINDS[3]);
        for (int i = 0; i < 4096; ++i) {
            final int x = i & 15, y = i >> 8, z = i >> 4 & 15;
            assertEquals(x == 3 && y == 4 && z == 5 ? KINDS[1] : KINDS[0], first.get(x, y, z));
            assertEquals(KINDS[0], second.get(x, y, z));
            assertEquals(x == 6 && y == 6 && z == 6 ? KINDS[3] : KINDS[0], copy.get(x, y, z));
        }
        check(first);
        check(second);
        check(copy);
        assertEquals(0, second.recreate().data.storage().getBits());
        assertArrayEquals(new long[0], second.data.storage().getRaw());
    }

    /** The biomes of each chunk ask the registry for its numbers again. */
    @Test
    void containersOfHoldersShareToo() {
        final net.minecraft.core.Registry<Block> registry = net.minecraft.core.registries.BuiltInRegistries.BLOCK;
        final Object first = new PalettedContainer<>(registry.asHolderIdMap(), Blocks.STONE.builtInRegistryHolder(), PalettedContainer.Strategy.SECTION_BIOMES, null).data;
        assertSame(first, new PalettedContainer<>(registry.asHolderIdMap(), Blocks.STONE.builtInRegistryHolder(), PalettedContainer.Strategy.SECTION_BIOMES, null).data);
    }
}
