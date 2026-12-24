package weft.worldgen;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.mojang.serialization.Lifecycle;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.lang.reflect.Field;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Every kind of world that the game has: a step is found for it, and makes the same chunks as Paper's way. */
class NoiseStepTest {

    private static HolderLookup.Provider registries;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        registries = VanillaRegistries.createLookup();
    }

    static List<ResourceKey<NoiseGeneratorSettings>> worlds() {
        return List.of(
            NoiseGeneratorSettings.OVERWORLD, NoiseGeneratorSettings.LARGE_BIOMES, NoiseGeneratorSettings.AMPLIFIED, NoiseGeneratorSettings.NETHER,
            NoiseGeneratorSettings.END, NoiseGeneratorSettings.CAVES, NoiseGeneratorSettings.FLOATING_ISLANDS
        );
    }

    private static Beardifier noStructures() {
        return new Beardifier(new ObjectArrayList<Beardifier.Rigid>().iterator(), new ObjectArrayList<JigsawJunction>().iterator());
    }

    @ParameterizedTest
    @MethodSource("worlds")
    @SuppressWarnings("unchecked")
    void sameChunks(final ResourceKey<NoiseGeneratorSettings> world) throws ReflectiveOperationException {
        final Holder<NoiseGeneratorSettings> holder = registries.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(world);
        final NoiseGeneratorSettings settings = holder.value();
        final RandomState mine = RandomState.create(settings, registries.lookupOrThrow(Registries.NOISE), 42L);
        final RandomState plain = RandomState.create(settings, registries.lookupOrThrow(Registries.NOISE), 42L);
        plain.weft$noiseStep = new NoiseSteps.Choice(settings, null);
        final NoiseStep step = NoiseSteps.of(settings, mine);
        assertNotNull(step, "no step for this world");

        final Holder<Biome> plains = registries.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
        final MappedRegistry<Biome> biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        Registry.register(biomes, Biomes.PLAINS, plains.value());
        biomes.freeze();
        final NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(new FixedBiomeSource(plains), holder);
        final Field fluids = NoiseBasedChunkGenerator.class.getDeclaredField("globalFluidPicker");
        fluids.setAccessible(true);
        final Aquifer.FluidPicker picker = ((Supplier<Aquifer.FluidPicker>) fluids.get(generator)).get();
        final NoiseSettings noise = settings.noiseSettings();
        final LevelHeightAccessor height = LevelHeightAccessor.create(Math.min(noise.minY(), 0), 384);

        for (final ChunkPos pos : new ChunkPos[] {new ChunkPos(0, 0), new ChunkPos(-1, 0), new ChunkPos(400, -300), new ChunkPos(1873740, -1873745)}) {
            final ProtoChunk theirs = new ProtoChunk(pos, UpgradeData.EMPTY, height, biomes, null);
            theirs.getOrCreateNoiseChunk(chunk -> NoiseChunk.forChunk(chunk, plain, noStructures(), settings, picker, Blender.empty()));
            generator.fillFromNoise(Blender.empty(), plain, null, theirs).join();

            final ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, height, biomes, null);
            for (final LevelChunkSection section : chunk.getSections()) {
                section.acquire();
            }
            assertNotNull(step.fill(chunk, noStructures()), "the step gave up");
            for (final LevelChunkSection section : chunk.getSections()) {
                section.release();
            }
            compare(theirs, chunk);
        }
    }

    private static void compare(final ChunkAccess theirs, final ChunkAccess mine) {
        for (int i = 0; i < theirs.getSections().length; ++i) {
            for (int j = 0; j < 4096; ++j) {
                final BlockState expected = theirs.getSection(i).getBlockState(j & 15, j >> 8, j >> 4 & 15);
                final BlockState actual = mine.getSection(i).getBlockState(j & 15, j >> 8, j >> 4 & 15);
                if (expected != actual) {
                    assertSame(expected, actual, mine.getPos() + " section " + i + " block " + (j & 15) + " " + (j >> 8) + " " + (j >> 4 & 15));
                }
            }
            assertEquals(theirs.getSection(i).hasOnlyAir(), mine.getSection(i).hasOnlyAir());
            assertEquals(theirs.getPostProcessing()[i], mine.getPostProcessing()[i], "marks for fluids");
        }
        for (final Heightmap.Types type : new Heightmap.Types[] {Heightmap.Types.OCEAN_FLOOR_WG, Heightmap.Types.WORLD_SURFACE_WG}) {
            assertArrayEquals(theirs.getOrCreateHeightmapUnprimed(type).getRawData(), mine.getOrCreateHeightmapUnprimed(type).getRawData());
        }
    }
}
