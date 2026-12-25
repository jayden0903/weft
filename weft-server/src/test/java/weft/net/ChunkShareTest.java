package weft.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.buffer.Unpooled;
import java.util.Random;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ChunkShareTest {

    private static final int SECTIONS = 6;
    private static final IdMapper<Holder<Biome>> BIOMES = new IdMapper<>();

    @BeforeAll
    static void start() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        for (int i = 0; i < 20; ++i) {
            BIOMES.add(new NoBiome());
        }
    }

    @AfterEach
    void nobodyWrote() {
        ChunkShare.written = false;
    }

    /** A holder is compared by identity here, so each has to be another object. */
    private static final class NoBiome implements Holder<Biome> {
        private final Holder<Biome> none = Holder.direct(null);
        @Override public Biome value() { return null; }
        @Override public boolean isBound() { return true; }
        @Override public boolean is(final net.minecraft.resources.ResourceLocation location) { return false; }
        @Override public boolean is(final net.minecraft.resources.ResourceKey<Biome> key) { return false; }
        @Override public boolean is(final java.util.function.Predicate<net.minecraft.resources.ResourceKey<Biome>> predicate) { return false; }
        @Override public boolean is(final net.minecraft.tags.TagKey<Biome> tag) { return false; }
        @Override public boolean is(final Holder<Biome> holder) { return this == holder; }
        @Override public java.util.stream.Stream<net.minecraft.tags.TagKey<Biome>> tags() { return this.none.tags(); }
        @Override public com.mojang.datafixers.util.Either<net.minecraft.resources.ResourceKey<Biome>, Biome> unwrap() { return this.none.unwrap(); }
        @Override public java.util.Optional<net.minecraft.resources.ResourceKey<Biome>> unwrapKey() { return java.util.Optional.empty(); }
        @Override public Kind kind() { return Kind.DIRECT; }
        @Override public boolean canSerializeIn(final net.minecraft.core.HolderOwner<Biome> owner) { return true; }
    }

    private static LevelChunkSection section() {
        return new LevelChunkSection(
            new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES, null),
            new PalettedContainer<>(BIOMES, BIOMES.byId(0), PalettedContainer.Strategy.SECTION_BIOMES, null)
        );
    }

    private static LevelChunkSection[] sections() {
        final LevelChunkSection[] sections = new LevelChunkSection[SECTIONS];
        for (int i = 0; i < SECTIONS; ++i) {
            sections[i] = section();
        }
        return sections;
    }

    private static byte[] asPaper(final LevelChunkSection[] sections) {
        final FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer());
        for (final LevelChunkSection section : sections) {
            section.write(out, null, 0);
        }
        final byte[] bytes = new byte[out.readableBytes()];
        out.readBytes(bytes);
        return bytes;
    }

    /** What an entry does with the sections of its chunk. */
    private static ChunkShare.Blocks refresh(final LevelChunkSection[] sections, final ChunkShare.Blocks known) {
        return refresh(sections, known, false);
    }

    private static ChunkShare.Blocks refresh(final LevelChunkSection[] sections, final ChunkShare.Blocks known, final boolean all) {
        if (known != null && known.matches(sections, all)) {
            return known;
        }
        final ChunkShare.Blocks blocks = new ChunkShare.Blocks(sections, known);
        if (!blocks.lent) {
            blocks.buffer = asPaper(sections);
            return blocks;
        }
        blocks.measure(known);
        blocks.write(known);
        return blocks;
    }

    @Test
    void theBytesAreWhatPaperWrites() {
        for (int seed = 0; seed < 40; ++seed) {
            final Random random = new Random(seed);
            final LevelChunkSection[] sections = sections();
            ChunkShare.Blocks blocks = null;
            int kinds = 1;
            for (int step = 0; step < 120; ++step) {
                if (random.nextInt(12) == 0) {
                    kinds = 1 + random.nextInt(random.nextBoolean() ? 12 : 700);
                }
                for (int i = random.nextInt(4) == 0 ? random.nextInt(400) : random.nextInt(3); i > 0; --i) {
                    final LevelChunkSection section = sections[random.nextInt(SECTIONS)];
                    final int x = random.nextInt(16), y = random.nextInt(16), z = random.nextInt(16);
                    final BlockState state = Block.BLOCK_STATE_REGISTRY.byId(random.nextInt(kinds));
                    switch (random.nextInt(4)) {
                        case 0 -> section.setBlockState(x, y, z, state, false);
                        case 1 -> section.setBlockState(x, y, z, state, true);
                        case 2 -> section.getStates().set(x, y, z, state); // past the counts of the section
                        default -> ((PalettedContainer<Holder<Biome>>) section.getBiomes()).set(x >> 2, y >> 2, z >> 2, BIOMES.byId(random.nextInt(20)));
                    }
                }
                if (random.nextInt(10) == 0) {
                    sections[random.nextInt(SECTIONS)] = section();
                }
                if (random.nextInt(10) == 0) {
                    sections[random.nextInt(SECTIONS)].recalcBlockCounts();
                }
                if (random.nextInt(6) == 0) {
                    sections[random.nextInt(SECTIONS)].weft$lend(); // the chunk is saved
                }
                blocks = refresh(sections, blocks);
                assertTrue(blocks.lent);
                assertArrayEquals(asPaper(sections), blocks.buffer, "seed " + seed + ", step " + step);
            }
        }
        assertFalse(ChunkShare.written);
    }

    @Test
    void onlyWhatHasChangedIsMadeAgain() {
        final LevelChunkSection[] sections = sections();
        for (final LevelChunkSection section : sections) {
            section.setBlockState(1, 2, 3, Blocks.STONE.defaultBlockState(), false);
        }
        final ChunkShare.Blocks first = refresh(sections, null);
        assertTrue(first == refresh(sections, first));
        final long before = ChunkShare.sectionsMade;
        sections[4].setBlockState(5, 5, 5, Blocks.OAK_LOG.defaultBlockState(), false);
        final ChunkShare.Blocks second = refresh(sections, first);
        assertEquals(1, ChunkShare.sectionsMade - before);
        assertArrayEquals(asPaper(sections), second.buffer);
    }

    /** A plugin that writes into the storage itself and then sends the chunk to those who see it: the next player who comes gets the new blocks too. */
    @Test
    void whoeverWritesAndSendsTheChunkIsNoticedAtOnce() {
        for (int i = 0; i < SECTIONS; ++i) {
            ChunkShare.written = false;
            final LevelChunkSection[] sections = sections();
            for (final LevelChunkSection section : sections) {
                section.setBlockState(1, 2, 3, Blocks.STONE.defaultBlockState(), false);
            }
            final ChunkShare.Blocks blocks = refresh(sections, null);
            sections[i].getStates().data.storage().set(77, 1);
            assertArrayEquals(asPaper(sections), refresh(sections, blocks, true).buffer, "section " + i);
        }
    }

    /** A plugin that writes into the storage itself: noticed after a few times, and from then on always. */
    @Test
    void whoeverWritesPastTheContainerIsNoticed() {
        final LevelChunkSection[] sections = sections();
        for (final LevelChunkSection section : sections) {
            section.setBlockState(1, 2, 3, Blocks.STONE.defaultBlockState(), false);
        }
        ChunkShare.Blocks blocks = refresh(sections, null);
        sections[3].getStates().data.storage().set(77, 1);
        for (int i = 0; i < SECTIONS / 2; ++i) {
            blocks = refresh(sections, blocks);
        }
        assertTrue(ChunkShare.written);
        assertArrayEquals(asPaper(sections), blocks.buffer);
        for (int i = 0; i < 20; ++i) {
            sections[i % SECTIONS].getStates().data.storage().set(100 + i, 1);
            blocks = refresh(sections, blocks);
            assertArrayEquals(asPaper(sections), blocks.buffer);
        }
    }

    @Test
    void howManyChunksAreKept() {
        assertEquals(640, ChunkShare.mostOfCrowd(1L << 30));
        assertEquals(1024, ChunkShare.mostOfCrowd(4L << 30));
        assertEquals(2048, ChunkShare.mostOfCrowd(64L << 30));
    }
}
