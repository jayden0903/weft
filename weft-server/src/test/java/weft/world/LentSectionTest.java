package weft.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.patches.starlight.light.SWMRNibbleArray;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.SharedConstants;
import net.minecraft.core.IdMapper;
import net.minecraft.core.Holder;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class LentSectionTest {

    @BeforeAll
    static void start() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static LevelChunkSection section() {
        final IdMapper<Holder<Biome>> biomes = new IdMapper<>();
        final Holder<Biome> biome = Holder.direct(null);
        biomes.add(biome);
        return new LevelChunkSection(
            new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES, null),
            new PalettedContainer<>(biomes, biome, PalettedContainer.Strategy.SECTION_BIOMES, null)
        );
    }

    private static BlockState[] blocks(final LevelChunkSection section) {
        final BlockState[] blocks = new BlockState[4096];
        for (int i = 0; i < blocks.length; ++i) {
            blocks[i] = section.getBlockState(i & 15, i >> 8, i >> 4 & 15);
        }
        return blocks;
    }

    private static LentSection lend(final LevelChunkSection section) {
        return LentSection.of(section, new SWMRNibbleArray(), new SWMRNibbleArray());
    }

    /** One array serves for all sections that a thread writes. */
    @Test
    void whatIsWrittenHasNothingOfTheSectionBefore() {
        final var codec = PalettedContainer.codecRW(
            Block.BLOCK_STATE_REGISTRY, BlockState.CODEC, PalettedContainer.Strategy.SECTION_STATES, Blocks.AIR.defaultBlockState(), null);
        final Random random = new Random(6);
        for (final int kinds : new int[] {900, 1, 5, 40, 2, 300, 1}) {
            final LevelChunkSection section = section();
            for (int i = 0; kinds > 1 && i < 3000; ++i) {
                section.setBlockState(random.nextInt(16), random.nextInt(16), random.nextInt(16), Block.BLOCK_STATE_REGISTRY.byId(random.nextInt(kinds)), false);
            }
            final var tag = codec.encodeStart(NbtOps.INSTANCE, section.getStates()).getOrThrow();
            final PalettedContainer<BlockState> read = codec.parse(NbtOps.INSTANCE, tag).getOrThrow();
            for (int i = 0; i < 4096; ++i) {
                assertSame(section.getBlockState(i & 15, i >> 8, i >> 4 & 15), read.get(i & 15, i >> 8, i >> 4 & 15));
            }
        }
    }

    /** From one state to so many that every kind of palette is passed, and each time somebody holds the section. */
    @Test
    void whoSavesSeesWhatWasThere() {
        final Random random = new Random(5);
        final LevelChunkSection section = section();
        for (int kinds = 1; kinds < 2000; kinds *= 2) {
            final LentSection lent = lend(section);
            final BlockState[] before = blocks(section);
            final boolean air = section.hasOnlyAir();
            for (int i = 0; i < 500; ++i) {
                final BlockState state = Block.BLOCK_STATE_REGISTRY.byId(random.nextInt(kinds));
                final int x = random.nextInt(16), y = random.nextInt(16), z = random.nextInt(16);
                assertSame(section.getBlockState(x, y, z), section.setBlockState(x, y, z, state, (i & 1) == 0));
                assertSame(state, section.getBlockState(x, y, z));
            }
            final BlockState[] after = blocks(section);
            final LevelChunkSection saved = lent.section();
            assertArrayEquals(before, blocks(saved));
            assertEquals(air, saved.hasOnlyAir());
            // the other side may write as well
            saved.setBlockState(1, 2, 3, Blocks.STONE.defaultBlockState());
            assertArrayEquals(after, blocks(section));
            assertSame(Blocks.STONE.defaultBlockState(), saved.getBlockState(1, 2, 3));
        }
    }

    @Test
    void copiesOnlyOnce() {
        final LevelChunkSection section = section();
        section.setBlockState(0, 0, 0, Blocks.STONE.defaultBlockState());
        final Object data = section.states.data;
        lend(section);
        assertSame(data, section.states.data);
        section.setBlockState(0, 0, 1, Blocks.STONE.defaultBlockState());
        final Object own = section.states.data;
        assertNotSame(data, own);
        section.setBlockState(0, 0, 2, Blocks.STONE.defaultBlockState());
        assertSame(own, section.states.data);
    }

    @Test
    void light() {
        final SWMRNibbleArray light = new SWMRNibbleArray();
        light.set(5, 7);
        light.updateVisible();
        final LentSection lent = LentSection.of(null, light, new SWMRNibbleArray(null, true));
        final byte[] expected = light.getSaveState().data;
        light.set(5, 3);
        light.set(6, 15);
        assertEquals(7, light.getVisible(5));
        light.updateVisible();
        assertEquals(3, light.getVisible(5));
        light.set(7, 1);
        light.updateVisible();
        assertEquals(15, light.getVisible(6));
        assertArrayEquals(expected, lent.light(false).data);
        assertNull(lent.light(true), "no light at all");
        assertNull(lent.section());

        light.setZero();
        light.updateVisible();
        final LentSection zero = LentSection.of(null, light, light);
        assertEquals(light.getSaveState().state, zero.light(false).state);
        assertNull(zero.light(false).data);
        light.setHidden();
        light.updateVisible();
        assertNull(light.getSaveState());
        assertNull(LentSection.of(null, light, light).light(true));
    }

    /** The last lamp of a section goes: the light engine hides the light and keeps its array. Then somebody places another one. */
    @Test
    void lightThatIsOnlyHiddenKeepsItsArray() {
        final SWMRNibbleArray light = new SWMRNibbleArray();
        light.set(5, 7);
        light.updateVisible();
        final LentSection lent = LentSection.of(null, light, new SWMRNibbleArray(null, true));
        light.setHidden();
        light.updateVisible();
        light.setNonNull();
        light.set(5, 3);
        light.updateVisible();
        assertEquals(3, light.getVisible(5));
        assertEquals(7, new SWMRNibbleArray(lent.light(false).data).getVisible(5));
    }

    /** Everything the light engine does with light, in any order, with somebody who saves it now and then. */
    @Test
    void lightInAnyOrder() {
        for (int seed = 0; seed < 300; ++seed) {
            final Random random = new Random(seed);
            final SWMRNibbleArray light = new SWMRNibbleArray(), twin = new SWMRNibbleArray(), other = new SWMRNibbleArray(); // nobody borrows from the twin
            other.set(17, 9);
            final List<LentSection> lent = new ArrayList<>();
            final List<SWMRNibbleArray.SaveState> expected = new ArrayList<>();
            for (int i = 0; i < 300; ++i) {
                final int step = random.nextInt(16), at = random.nextInt(4096), value = random.nextInt(16);
                for (final SWMRNibbleArray each : new SWMRNibbleArray[] {light, twin}) {
                    switch (step) {
                        case 0 -> each.setHidden();
                        case 1, 2 -> each.setNonNull();
                        case 3 -> { if (value == 0) each.setNull(); }
                        case 4 -> { if (value == 0) each.setUninitialised(); }
                        case 5 -> { if (value < 4) each.setFull(); }
                        case 6 -> { if (value < 4) each.setZero(); }
                        case 7 -> { if (value < 4 && !each.isNullNibbleUpdating()) each.extrudeLower(other); }
                        case 8, 9, 10, 11 -> { if (!each.isNullNibbleUpdating()) each.set(at, value); }
                        case 12, 13 -> each.updateVisible();
                        default -> { }
                    }
                }
                if (step >= 14) {
                    expected.add(light.getSaveState());
                    lent.add(LentSection.of(null, light, light));
                }
                assertSameLight(twin.getSaveState(), light.getSaveState(), seed);
            }
            for (int i = 0; i < lent.size(); ++i) {
                assertSameLight(expected.get(i), lent.get(i).light((i & 1) == 0), seed);
            }
        }
    }

    private static void assertSameLight(final SWMRNibbleArray.SaveState expected, final SWMRNibbleArray.SaveState light, final int seed) {
        assertEquals(expected == null ? -1 : expected.state, light == null ? -1 : light.state, "seed " + seed);
        assertArrayEquals(expected == null ? null : expected.data, light == null ? null : light.data, "seed " + seed);
    }

    /** Some plugins write blocks on threads of their own, with the lock that Paper has put around that. */
    @Test
    void whatIsLentStaysAlsoWhileAnotherThreadWrites() throws InterruptedException {
        final LevelChunkSection section = section();
        for (int i = 0; i < 4096; ++i) {
            section.setBlockState(i & 15, i >> 8, i >> 4 & 15, Block.BLOCK_STATE_REGISTRY.byId(i % 200));
        }
        final AtomicBoolean end = new AtomicBoolean();
        final Thread writer = new Thread(() -> {
            final Random random = new Random(8);
            while (!end.get()) {
                section.states.set(random.nextInt(16), random.nextInt(16), random.nextInt(16), Block.BLOCK_STATE_REGISTRY.byId(random.nextInt(200)));
            }
        });
        writer.start();
        int changed = 0;
        try {
            for (int i = 0; i < 100_000; ++i) {
                final long[] data = lend(section).section().states.data.storage().getRaw();
                final long[] before = data.clone();
                Thread.onSpinWait();
                changed += Arrays.equals(before, data) ? 0 : 1;
            }
        } finally {
            end.set(true);
            writer.join();
        }
        assertEquals(0, changed, "of 100,000 lent sections had a block that came later");
    }

    /** Without the lock two threads may still share a section, as long as each has its own part of the storage. Both find it lent at the same moment. */
    @Test
    void noBlockIsLostIfTwoThreadsTakeItBack() throws Exception {
        final LevelChunkSection section = section();
        final BlockState[] states = new BlockState[16];
        for (int i = 0; i < 4096; ++i) {
            section.setBlockState(i & 15, i >> 8, i >> 4 & 15, states[i & 15] = Block.BLOCK_STATE_REGISTRY.byId(i & 15));
        }
        final CyclicBarrier barrier = new CyclicBarrier(2);
        final int rounds = 20_000;
        final Thread other = new Thread(() -> {
            try {
                for (int i = 0; i < rounds; ++i) {
                    barrier.await();
                    layer(section, 15, states[i & 15]);
                    barrier.await();
                }
            } catch (final Exception e) {
                throw new IllegalStateException(e);
            }
        });
        other.start();
        int lost = 0;
        for (int i = 0; i < rounds; ++i) {
            lend(section);
            barrier.await();
            layer(section, 0, states[i + 1 & 15]);
            barrier.await();
            for (int at = 0; at < 256; ++at) {
                lost += section.getBlockState(at & 15, 0, at >> 4) == states[i + 1 & 15] ? 0 : 1;
                lost += section.getBlockState(at & 15, 15, at >> 4) == states[i & 15] ? 0 : 1;
            }
        }
        other.join();
        assertEquals(0, lost);
    }

    private static void layer(final LevelChunkSection section, final int y, final BlockState state) {
        for (int at = 0; at < 256; ++at) {
            section.states.getAndSetUnchecked(at & 15, y, at >> 4, state);
        }
    }

    /** What players get sent is the array of the chunk itself, and stays as it was when the light changes. */
    @Test
    void lightForPlayers() {
        final SWMRNibbleArray light = new SWMRNibbleArray();
        assertTrue(light.weft$lentNibble().isEmpty());
        light.set(5, 7);
        light.updateVisible();
        final byte[] lent = light.weft$lentNibble().getData();
        assertSame(lent, light.weft$lentNibble().getData());
        final byte[] before = lent.clone();
        light.set(5, 3);
        light.set(4000, 15);
        assertArrayEquals(before, lent);
        light.updateVisible();
        assertArrayEquals(before, lent);
        assertEquals(3, light.getVisible(5));
        assertEquals(15, light.getVisible(4000));
        final byte[] now = light.toVanillaNibble().getData();
        assertArrayEquals(now, light.weft$lentNibble().getData());
        light.setNull();
        light.updateVisible();
        assertNull(light.weft$lentNibble());
    }
}
