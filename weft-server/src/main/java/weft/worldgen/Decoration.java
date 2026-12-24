package weft.worldgen;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.CrashReport;
import net.minecraft.ReportedException;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The step that puts structures and features into a chunk ({@link ChunkGenerator#addVanillaDecorations}). Which features there are, and in which order, only depends on the
 * set of biomes around the chunk, so Paper's lists are built once per set and not once per chunk. The set also tells for most features that no biome around forbids them.
 * One per chunk generator; any thread.
 */
public final class Decoration {

    public static final Switch SWITCH = Switch.of("gen.decoration", true);
    private static final int MOST = 1024;
    private static final int STEPS = GenerationStep.Decoration.values().length;

    private final ChunkGenerator generator;
    private volatile Plan[] plans = {};
    private volatile Structures structures;

    public Decoration(final ChunkGenerator generator) {
        this.generator = generator;
    }

    /** The blocks of 3x3 chunks whose biome can only be one of those that are in these chunks: it is taken from a cell at most 4 blocks away. */
    public record Area(int minX, int minZ, int maxX, int maxZ) {

        static Area around(final ChunkPos pos) {
            return new Area(pos.getMinBlockX() - 16 + 4, pos.getMinBlockZ() - 16 + 4, pos.getMaxBlockX() + 16 - 4, pos.getMaxBlockZ() + 16 - 4);
        }

        boolean contains(final int x, final int z) {
            return x >= this.minX && x <= this.maxX && z >= this.minZ && z <= this.maxZ;
        }
    }

    /** What Paper finds for one set of biomes. {@code everywhere}: all of them have the feature. */
    private record Plan(Holder<Biome>[] biomes, long hash, List<FeatureSorter.StepFeatureData> from, int[][] numbers, PlacedFeature[][] features, boolean[][] everywhere) {
    }

    private record Structures(Registry<Structure> registry, Structure[][] byStep) {
    }

    @SuppressWarnings("unchecked")
    private static final class Found implements Consumer<Holder<Biome>> {

        private Holder<Biome>[] biomes = new Holder[8];
        private int size;

        @Override
        public void accept(final Holder<Biome> biome) {
            for (int i = 0; i < this.size; ++i) {
                if (this.biomes[i] == biome) {
                    return;
                }
            }
            for (int i = 0; i < this.size; ++i) {
                if (this.biomes[i].equals(biome)) {
                    return;
                }
            }
            if (this.size == this.biomes.length) {
                this.biomes = Arrays.copyOf(this.biomes, this.size * 2);
            }
            this.biomes[this.size++] = biome;
        }

        private boolean contains(final Holder<Biome> biome) {
            for (int i = 0; i < this.size; ++i) {
                if (this.biomes[i] == biome) {
                    return true;
                }
            }
            return false;
        }
    }

    public void run(final WorldGenLevel level, final ChunkAccess chunk, final StructureManager structureManager, final List<FeatureSorter.StepFeatureData> steps, final BoundingBox writable) {
        final ChunkPos pos = chunk.getPos();
        final SectionPos sectionPos = SectionPos.of(pos, level.getMinSectionY());
        final BlockPos origin = sectionPos.origin();
        final WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(0L)); // gets its seed on the next line
        final long seed = random.setDecorationSeed(level.getSeed(), origin.getX(), origin.getZ());
        final Found found = new Found();
        for (int x = pos.x - 1; x <= pos.x + 1; ++x) {
            for (int z = pos.z - 1; z <= pos.z + 1; ++z) {
                for (final LevelChunkSection section : level.getChunk(x, z).getSections()) {
                    section.weft$eachBiome(found);
                }
            }
        }
        final Plan plan = this.plan(found, steps);
        if (Weft.VERIFY) {
            this.verify(level, pos, plan, steps);
        }
        final Structure[][] structures = structureManager.shouldGenerateStructures() ? this.structures(level.registryAccess().lookupOrThrow(Registries.STRUCTURE)) : null;
        try {
            final Area area = Area.around(pos);
            final var seeds = level.getMinecraftWorld().paperConfig().featureSeeds.features;
            final int max = Math.max(STEPS, steps.size());
            for (int step = 0; step < max; ++step) {
                if (structures != null && step < structures.length) {
                    this.placeStructures(level, chunk, structureManager, structures[step], random, seed, step, sectionPos, writable);
                }
                if (step >= steps.size()) {
                    continue;
                }
                final int[] numbers = plan.numbers[step];
                for (int i = 0; i < numbers.length; ++i) {
                    final PlacedFeature feature = plan.features[step][i];
                    final Supplier<String> name = () -> level.registryAccess().lookupOrThrow(Registries.PLACED_FEATURE).getResourceKey(feature).map(Object::toString).orElseGet(feature::toString);
                    // as in Paper: feature seeds of the configuration
                    long featureSeed = seed;
                    final long ownSeed = seeds.getLong(feature.feature());
                    if (ownSeed != -1) {
                        featureSeed = random.setDecorationSeed(ownSeed, origin.getX(), origin.getZ());
                    }
                    random.setFeatureSeed(featureSeed, numbers[i], step);
                    try {
                        level.setCurrentlyGenerating(name);
                        if (Positions.SWITCH.on()) {
                            Positions.place(feature, new PlacementContext(level, this.generator, Optional.of(feature)), random, origin, plan.everywhere[step][i] ? area : null);
                        } else {
                            feature.placeWithBiomeCheck(level, this.generator, random, origin);
                        }
                    } catch (final Exception ex) {
                        final CrashReport report = CrashReport.forThrowable(ex, "Feature placement");
                        report.addCategory("Feature").setDetail("Description", name::get);
                        throw new ReportedException(report);
                    }
                }
            }
            level.setCurrentlyGenerating(null);
        } catch (final Exception ex) {
            final CrashReport report = CrashReport.forThrowable(ex, "Biome decoration");
            report.addCategory("Generation").setDetail("CenterX", pos.x).setDetail("CenterZ", pos.z).setDetail("Decoration Seed", seed);
            throw new ReportedException(report);
        }
    }

    /** The lists as Paper makes them for every chunk. */
    private void verify(final WorldGenLevel level, final ChunkPos pos, final Plan plan, final List<FeatureSorter.StepFeatureData> steps) {
        final Set<Holder<Biome>> biomes = new java.util.HashSet<>();
        ChunkPos.rangeClosed(pos, 1).forEach(near -> {
            for (final LevelChunkSection section : level.getChunk(near.x, near.z).getSections()) {
                section.getBiomes().getAll(biomes::add);
            }
        });
        biomes.retainAll(this.generator.getBiomeSource().possibleBiomes());
        for (int step = 0; step < steps.size(); ++step) {
            final java.util.TreeSet<Integer> numbers = new java.util.TreeSet<>();
            for (final Holder<Biome> biome : biomes) {
                final List<HolderSet<PlacedFeature>> own = this.generator.generationSettingsGetter.apply(biome).features();
                if (step < own.size()) {
                    for (final Holder<PlacedFeature> feature : own.get(step)) {
                        numbers.add(steps.get(step).indexMapping().applyAsInt(feature.value()));
                    }
                }
            }
            final int at = step;
            Verify.check("gen.decoration plan", Arrays.equals(plan.numbers[step], numbers.stream().mapToInt(Integer::intValue).toArray()), () -> pos + " step " + at + " is " + numbers);
        }
    }

    private void placeStructures(
        final WorldGenLevel level, final ChunkAccess chunk, final StructureManager structureManager, final Structure[] structures, final WorldgenRandom random, final long seed,
        final int step, final SectionPos sectionPos, final BoundingBox writable
    ) {
        for (int i = 0; i < structures.length; ++i) {
            final Structure structure = structures[i];
            // no random number is drawn for a structure that is not here, and everybody else sets the seed first
            final LongSet references = level.getChunk(sectionPos.x(), sectionPos.z(), ChunkStatus.STRUCTURE_REFERENCES).getReferencesForStructure(structure);
            if (references.isEmpty()) {
                continue;
            }
            random.setFeatureSeed(seed, i, step);
            final Supplier<String> name = () -> level.registryAccess().lookupOrThrow(Registries.STRUCTURE).getResourceKey(structure).map(Object::toString).orElseGet(structure::toString);
            try {
                level.setCurrentlyGenerating(name);
                for (final StructureStart start : structureManager.startsForStructure(sectionPos, structure)) {
                    start.placeInChunk(level, structureManager, this.generator, random, writable, chunk.getPos());
                }
            } catch (final Exception ex) {
                final CrashReport report = CrashReport.forThrowable(ex, "Feature placement");
                report.addCategory("Feature").setDetail("Description", name::get);
                throw new ReportedException(report);
            }
        }
    }

    private Structure[][] structures(final Registry<Structure> registry) {
        Structures known = this.structures;
        if (known == null || known.registry != registry) {
            final Structure[][] byStep = new Structure[STEPS][];
            for (int i = 0; i < STEPS; ++i) {
                final int step = i;
                byStep[i] = registry.stream().filter(structure -> structure.step().ordinal() == step).toArray(Structure[]::new);
            }
            this.structures = known = new Structures(registry, byStep);
        }
        return known.byStep;
    }

    private Plan plan(final Found found, final List<FeatureSorter.StepFeatureData> steps) {
        long hash = found.size;
        for (int i = 0; i < found.size; ++i) {
            final long one = System.identityHashCode(found.biomes[i]) * 0x9E3779B97F4A7C15L;
            hash += one ^ one >>> 29;
        }
        final Plan[] plans = this.plans;
        search:
        for (final Plan plan : plans) {
            if (plan.hash != hash || plan.biomes.length != found.size || plan.from != steps) {
                continue;
            }
            for (final Holder<Biome> biome : plan.biomes) {
                if (!found.contains(biome)) {
                    continue search;
                }
            }
            return plan;
        }
        final Plan made = this.make(Arrays.copyOf(found.biomes, found.size), hash, steps);
        synchronized (this) {
            final Plan[] old = this.plans;
            final Plan[] next = old.length >= MOST ? new Plan[1] : Arrays.copyOf(old, old.length + 1);
            next[next.length - 1] = made;
            this.plans = next;
        }
        return made;
    }

    private Plan make(final Holder<Biome>[] biomes, final long hash, final List<FeatureSorter.StepFeatureData> steps) {
        // a plugin can put biomes into a chunk that the generator does not know: they bring no features
        final Set<Holder<Biome>> possible = this.generator.getBiomeSource().possibleBiomes();
        boolean allKnown = true;
        for (final Holder<Biome> biome : biomes) {
            allKnown &= possible.contains(biome);
        }
        final int size = steps.size();
        final int[][] numbers = new int[size][];
        final PlacedFeature[][] features = new PlacedFeature[size][];
        final boolean[][] everywhere = new boolean[size][];
        for (int step = 0; step < size; ++step) {
            final FeatureSorter.StepFeatureData data = steps.get(step);
            final it.unimi.dsi.fastutil.ints.IntOpenHashSet set = new it.unimi.dsi.fastutil.ints.IntOpenHashSet();
            for (final Holder<Biome> biome : biomes) {
                if (!possible.contains(biome)) {
                    continue;
                }
                final List<HolderSet<PlacedFeature>> own = this.generator.generationSettingsGetter.apply(biome).features();
                if (step < own.size()) {
                    for (final Holder<PlacedFeature> feature : own.get(step)) {
                        set.add(data.indexMapping().applyAsInt(feature.value()));
                    }
                }
            }
            numbers[step] = set.toIntArray();
            Arrays.sort(numbers[step]);
            features[step] = new PlacedFeature[numbers[step].length];
            everywhere[step] = new boolean[numbers[step].length];
            for (int i = 0; i < numbers[step].length; ++i) {
                final PlacedFeature feature = data.features().get(numbers[step][i]);
                features[step][i] = feature;
                boolean all = allKnown;
                for (final Holder<Biome> biome : biomes) {
                    all = all && this.generator.getBiomeGenerationSettings(biome).hasFeature(feature);
                }
                everywhere[step][i] = all;
            }
        }
        return new Plan(biomes, hash, steps, numbers, features, everywhere);
    }
}
