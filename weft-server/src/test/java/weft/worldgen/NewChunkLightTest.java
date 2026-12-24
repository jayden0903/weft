package weft.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ca.spottedleaf.moonrise.patches.starlight.light.BlockStarLightEngine;
import ca.spottedleaf.moonrise.patches.starlight.light.SWMRNibbleArray;
import ca.spottedleaf.moonrise.patches.starlight.light.SkyStarLightEngine;
import ca.spottedleaf.moonrise.patches.starlight.light.StarLightEngine;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;
import weft.Verify;

/**
 * Small worlds of random blocks whose chunks get their light in a random order, by rows and by Starlight from the same start. In between, blocks change, and chunks are stored and
 * loaded, or gone and made again. All levels and states of the arrays have to be the same in every chunk around.
 */
class NewChunkLightTest {

    private static final int SIZE = 5;
    private static final int MIN_Y = -32;
    private static final int SECTIONS = Integer.getInteger("weft.test.sections", 10); // 62 are the most that go by rows

    private static Unsafe unsafe;
    private static ServerLevel level;
    private static List<BlockState> all;
    private static final List<BlockState> SHAPED = new ArrayList<>();
    private static final List<BlockState> SHINING = new ArrayList<>();
    private static final List<BlockState> ODD = new ArrayList<>();
    private static final List<BlockState> CLOSED = new ArrayList<>();
    private static final List<BlockState> OPEN = new ArrayList<>();

    @BeforeAll
    static void bootstrap() throws ReflectiveOperationException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        for (final Block block : List.of(Blocks.STONE, Blocks.DIRT, Blocks.DEEPSLATE)) {
            CLOSED.add(block.defaultBlockState());
        }
        for (final Block block : List.of(Blocks.WATER, Blocks.OAK_LEAVES, Blocks.GLASS, Blocks.CAVE_AIR, Blocks.SHORT_GRASS)) {
            OPEN.add(block.defaultBlockState());
        }
        final Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        unsafe = (Unsafe) field.get(null);
        level = (ServerLevel) unsafe.allocateInstance(ServerLevel.class);
        set(Level.class, "minY", level, MIN_Y);
        set(Level.class, "height", level, SECTIONS * 16);
        set(Level.class, "maxY", level, MIN_Y + SECTIONS * 16 - 1);
        set(Level.class, "minSectionY", level, MIN_Y >> 4);
        set(Level.class, "maxSectionY", level, (MIN_Y >> 4) + SECTIONS - 1);
        set(Level.class, "sectionsCount", level, SECTIONS);
        // no block of the game takes 2 to 14 levels, those of a plugin may
        int opacity = 2;
        for (final Block block : List.of(Blocks.WHITE_WOOL, Blocks.RED_WOOL, Blocks.BLUE_WOOL, Blocks.GREEN_WOOL, Blocks.STONE_SLAB, Blocks.OAK_STAIRS)) {
            for (final BlockState state : block.getStateDefinition().getPossibleStates()) {
                set(BlockBehaviour.BlockStateBase.class, "lightBlock", state, opacity);
                state.weft$light = 0;
                ODD.add(state);
                opacity = opacity == 14 ? 2 : opacity + 1;
            }
        }
        all = new ArrayList<>();
        for (final BlockState state : Block.BLOCK_STATE_REGISTRY) {
            all.add(state);
            if (LightRows.isShaped(state)) {
                SHAPED.add(state);
            }
            if (state.getLightEmission() > 0) {
                SHINING.add(state);
            }
        }
        assertTrue(SHAPED.size() > 1_000 && SHINING.size() > 100);
    }

    @AfterAll
    static void putBack() {
        ODD.forEach(BlockState::initCache);
    }

    private static void set(final Class<?> owner, final String name, final Object object, final int value) throws NoSuchFieldException {
        unsafe.putInt(object, unsafe.objectFieldOffset(owner.getDeclaredField(name)), value);
    }

    private static final class World implements LightChunkGetter {
        final Long2ObjectOpenHashMap<ProtoChunk> chunks = new Long2ObjectOpenHashMap<>();
        final SkyStarLightEngine sky = new SkyStarLightEngine(level);
        final BlockStarLightEngine block = new BlockStarLightEngine(level);

        @Override
        public LightChunk getChunkForLighting(final int chunkX, final int chunkZ) {
            return this.chunks.get(ChunkPos.asLong(chunkX, chunkZ));
        }

        @Override
        public void onLightUpdate(final LightLayer layer, final SectionPos pos) {
        }

        @Override
        public BlockGetter getLevel() {
            return level;
        }

        boolean isLit(final ProtoChunk chunk) {
            return chunk.isLightCorrect();
        }
    }

    private static <T> T any(final Random random, final List<T> of) {
        return of.get(random.nextInt(of.size()));
    }

    /** The blocks of a section: nothing, noise, closed with holes, or floors and roofs. */
    private static LevelChunkSection section(final Random random, final int style, final boolean islands) {
        final PalettedContainer<BlockState> states = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES, null);
        if (islands ? random.nextInt(8) == 0 : random.nextInt(10) >= style) {
            final List<BlockState> palette = new ArrayList<>();
            final int kinds = 1 + random.nextInt(random.nextInt(12) == 0 ? 400 : random.nextInt(3) == 0 ? 60 : 12);
            final int mostly = random.nextInt(5);
            for (int i = 0; i < kinds; ++i) {
                palette.add(switch (random.nextInt(5) == 0 ? random.nextInt(6) : mostly) {
                    case 0 -> any(random, CLOSED);
                    case 1 -> any(random, OPEN);
                    case 2 -> any(random, SHAPED);
                    case 3 -> random.nextInt(3) == 0 ? any(random, ODD) : any(random, CLOSED);
                    case 4 -> any(random, all);
                    default -> any(random, SHINING);
                });
            }
            final int dense = random.nextInt(4);
            final BlockState ground = random.nextBoolean() ? any(random, CLOSED) : any(random, palette);
            for (int y = 0; y < 16; ++y) {
                final boolean floor = dense == 3 && random.nextInt(5) == 0;
                for (int i = 0; i < 256; ++i) {
                    final BlockState state;
                    if (floor) {
                        state = random.nextInt(100) == 0 ? Blocks.AIR.defaultBlockState() : ground;
                    } else {
                        state = random.nextInt(switch (dense) {
                            case 0 -> 2;
                            case 1 -> 8;
                            case 2 -> 200;
                            default -> 60;
                        }) == 0 ? any(random, palette) : dense == 1 && random.nextInt(3) != 0 ? ground : Blocks.AIR.defaultBlockState();
                    }
                    if (state != Blocks.AIR.defaultBlockState()) {
                        states.set(i & 15, y, i >> 4, state);
                    }
                }
            }
        }
        return new LevelChunkSection(states, null);
    }

    private static ProtoChunk chunk(final Random random, final int x, final int z, final boolean islands) {
        final LevelChunkSection[] sections = new LevelChunkSection[SECTIONS];
        final int style = random.nextInt(11);
        for (int i = 0; i < SECTIONS; ++i) {
            sections[i] = section(random, Math.min(10, style + i), islands);
        }
        final ProtoChunk chunk = new ProtoChunk(new ChunkPos(x, z), UpgradeData.EMPTY, sections, null, null, LevelHeightAccessor.create(MIN_Y, SECTIONS * 16), null, null);
        chunk.setPersistedStatus(ChunkStatus.LIGHT);
        return chunk;
    }

    /** Blocks change in chunks that have light. */
    private static void change(final Random random, final World world) {
        final ProtoChunk chunk = any(random, new ArrayList<>(world.chunks.values()));
        if (!world.isLit(chunk)) {
            return;
        }
        final Boolean[] before = StarLightEngine.getEmptySectionsForChunk(chunk);
        final Set<BlockPos> changed = new HashSet<>();
        for (int i = random.nextInt(12); i >= 0; --i) {
            final int border = random.nextInt(4);
            final int x = border == 0 ? 0 : border == 1 ? 15 : random.nextInt(16);
            final int z = border == 2 ? 0 : border == 3 ? 15 : random.nextInt(16);
            final int y = random.nextInt(SECTIONS * 16);
            chunk.getSections()[y >> 4].setBlockState(x, y & 15, z, random.nextBoolean() ? Blocks.AIR.defaultBlockState() : any(random, random.nextBoolean() ? SHINING : all), false);
            changed.add(new BlockPos(chunk.getPos().getMinBlockX() + x, MIN_Y + y, chunk.getPos().getMinBlockZ() + z));
        }
        final Boolean[] after = StarLightEngine.getEmptySectionsForChunk(chunk);
        boolean any = false;
        for (int i = 0; i < SECTIONS; ++i) {
            if (after[i].equals(before[i])) {
                after[i] = null;
            } else {
                any = true;
            }
        }
        world.sky.blocksChangedInChunk(world, chunk.getPos().x, chunk.getPos().z, changed, any ? after.clone() : null);
        world.block.blocksChangedInChunk(world, chunk.getPos().x, chunk.getPos().z, changed, any ? after.clone() : null);
    }

    private static SWMRNibbleArray[] stored(final Random random, final SWMRNibbleArray[] nibbles) {
        final boolean wrong = random.nextInt(4) == 0; // of a world that something else has changed
        final SWMRNibbleArray[] out = new SWMRNibbleArray[nibbles.length];
        for (int i = 0; i < out.length; ++i) {
            final SWMRNibbleArray.SaveState state = nibbles[i].getSaveState();
            for (int j = wrong && state != null && state.data != null ? 30 : 0; j > 0; --j) {
                state.data[random.nextInt(2048)] = (byte) random.nextInt();
            }
            out[i] = state == null ? new SWMRNibbleArray(null, true) : new SWMRNibbleArray(state.data, state.state);
        }
        return out;
    }

    /** A chunk with light is stored and comes back, which forgets what the engines know about it. */
    private static void store(final Random random, final World world) {
        final ProtoChunk chunk = any(random, new ArrayList<>(world.chunks.values()));
        if (!world.isLit(chunk)) {
            return;
        }
        chunk.starlight$setSkyNibbles(stored(random, chunk.starlight$getSkyNibbles()));
        chunk.starlight$setBlockNibbles(stored(random, chunk.starlight$getBlockNibbles()));
        chunk.starlight$setSkyEmptinessMap(null);
        chunk.starlight$setBlockEmptinessMap(null);
        final Boolean[] empty = StarLightEngine.getEmptySectionsForChunk(chunk);
        world.sky.handleEmptySectionChanges(world, chunk.getPos().x, chunk.getPos().z, empty.clone());
        world.block.handleEmptySectionChanges(world, chunk.getPos().x, chunk.getPos().z, empty.clone());
        world.sky.checkChunkEdges(world, chunk.getPos().x, chunk.getPos().z);
        world.block.checkChunkEdges(world, chunk.getPos().x, chunk.getPos().z);
    }

    /** A chunk with light is gone without having been stored, and is made again. What its light did to the chunks around is still there. */
    private static ProtoChunk forget(final Random random, final World world, final boolean islands) {
        final ProtoChunk chunk = any(random, new ArrayList<>(world.chunks.values()));
        if (!world.isLit(chunk)) {
            return null;
        }
        final ProtoChunk again = chunk(random, chunk.getPos().x, chunk.getPos().z, islands);
        world.chunks.put(again.getPos().toLong(), again);
        return again;
    }

    private static long differences() {
        long out = 0L;
        for (final String part : Verify.json().split("}")) {
            if (part.contains("gen.lightrows")) {
                out += Long.parseLong(part.substring(part.lastIndexOf(':') + 1));
            }
        }
        return out;
    }

    @Test
    void asStarlight() {
        assumeTrue(NewChunkLight.SWITCH.on());
        final int worlds = Integer.getInteger("weft.test.worlds", 40);
        final long first = Long.getLong("weft.test.seed", 1L);
        final List<Long> wrong = new ArrayList<>(); // seeds
        for (long seed = first; seed < first + worlds; ++seed) {
            final long before = differences();
            final Random random = new Random(seed);
            final World world = new World();
            final boolean islands = random.nextBoolean(); // sections without an array lie between others
            final List<ProtoChunk> order = new ArrayList<>();
            for (int x = -1; x <= SIZE; ++x) {
                for (int z = -1; z <= SIZE; ++z) {
                    final ProtoChunk chunk = chunk(random, x, z, islands);
                    world.chunks.put(chunk.getPos().toLong(), chunk);
                    if (x >= 0 && z >= 0 && x < SIZE && z < SIZE) {
                        order.add(chunk);
                    }
                }
            }
            Collections.shuffle(order, random);
            final int changes = random.nextInt(3);
            final int stores = random.nextInt(3);
            final boolean forgets = random.nextInt(3) == 0;
            final ArrayDeque<ProtoChunk> left = new ArrayDeque<>(order);
            while (!left.isEmpty()) {
                final ProtoChunk chunk = left.poll();
                for (int i = 0; i < changes; ++i) {
                    change(random, world);
                }
                if (random.nextInt(3) < stores) {
                    store(random, world);
                }
                if (forgets && random.nextInt(4) == 0) {
                    final ProtoChunk again = forget(random, world, islands);
                    if (again != null) {
                        if (random.nextBoolean()) {
                            left.addFirst(again); // the next one is lit while its old light is still around
                        } else {
                            left.addLast(again);
                        }
                    }
                }
                NewChunkLight.verify(world, chunk, StarLightEngine.getEmptySectionsForChunk(chunk), world.sky, world.block);
                chunk.setLightCorrect(true);
            }
            if (differences() != before) {
                wrong.add(seed);
            }
        }
        assertEquals(List.of(), wrong, Verify.json());
        assertTrue(differences() == 0L && Verify.json().contains("gen.lightrows sky by rows") && Verify.json().contains("gen.lightrows blocks by rows"));
    }

    /** Three threads, each with its own engines, light chunks of one world wherever nobody else is at work, as the tasks of the server do. */
    @Test
    void onSeveralThreads() throws InterruptedException {
        assumeTrue(NewChunkLight.SWITCH.on());
        final long before = differences();
        final int size = 16;
        for (long seed = 1L; seed <= Integer.getInteger("weft.test.worlds", 40) / 10; ++seed) {
            final Random random = new Random(seed);
            final World world = new World();
            final List<ProtoChunk> order = new ArrayList<>();
            for (int x = -1; x <= size; ++x) {
                for (int z = -1; z <= size; ++z) {
                    final ProtoChunk chunk = chunk(random, x, z, (seed & 1L) == 0L);
                    world.chunks.put(chunk.getPos().toLong(), chunk);
                    if (x >= 0 && z >= 0 && x < size && z < size) {
                        order.add(chunk);
                    }
                }
            }
            Collections.shuffle(order, random);
            final List<ChunkPos> busy = new ArrayList<>();
            final AtomicInteger most = new AtomicInteger();
            final AtomicReference<Throwable> failed = new AtomicReference<>();
            final Thread[] threads = new Thread[3];
            for (int i = 0; i < threads.length; ++i) {
                threads[i] = new Thread(() -> {
                    final SkyStarLightEngine sky = new SkyStarLightEngine(level);
                    final BlockStarLightEngine block = new BlockStarLightEngine(level);
                    try {
                        while (failed.get() == null) { // the others would wait for its chunk
                            ProtoChunk chunk = null;
                            synchronized (busy) {
                                if (order.isEmpty()) {
                                    return;
                                }
                                for (final ProtoChunk next : order) {
                                    // the comparison also needs the chunks two further on to stay as they are
                                    if (busy.stream().allMatch(other -> other.getChessboardDistance(next.getPos()) > 3)) {
                                        chunk = next;
                                        break;
                                    }
                                }
                                if (chunk != null) {
                                    order.remove(chunk);
                                    busy.add(chunk.getPos());
                                    most.accumulateAndGet(busy.size(), Math::max);
                                }
                            }
                            if (chunk != null) {
                                NewChunkLight.verify(world, chunk, StarLightEngine.getEmptySectionsForChunk(chunk), sky, block);
                                chunk.setLightCorrect(true);
                                synchronized (busy) {
                                    busy.remove(chunk.getPos());
                                }
                            }
                            Thread.sleep(1L);
                        }
                    } catch (final Throwable error) {
                        failed.set(error);
                    }
                });
                threads[i].start();
            }
            for (final Thread thread : threads) {
                thread.join();
            }
            assertNull(failed.get());
            assertEquals(3, most.get());
        }
        assertEquals(before, differences(), Verify.json());
    }
}
