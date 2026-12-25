package weft.spawn;

import com.google.common.collect.ImmutableMap;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.util.random.WeightedRandomList;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.SpawnPlacementType;
import net.minecraft.world.entity.SpawnPlacementTypes;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSpawnOverride;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressStructure;
import org.bukkit.craftbukkit.generator.CustomChunkGenerator;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.ai.StateFacts;
import weft.entity.ClassInfo;

/**
 * What each mob category can spawn anywhere in one level, collected from all biomes and structures: plugins can put any
 * registered biome into any world. Used to skip spawn attempts that cannot succeed.
 *
 * <p>Plugins edit the spawn lists, the spawn rules and the configuration while the server runs. {@link #update()} compares
 * everything that the tables were made from and makes them again after a change. That takes about a microsecond.</p>
 */
public final class SpawnTables {

    public static final int GROUND = 1;
    public static final int WATER = 2;
    public static final int LAVA = 4;
    /** Some type of the category can spawn inside any block, or a plugin decides about the block. */
    public static final int ANYWHERE = 8;

    /** One more bit next to those of the categories: some type has a spawn cost in the biome. */
    static final int COSTS = 1 << 16;
    /** Water may freeze somewhere in the biome. */
    public static final int FREEZES = 1 << 17;
    /** There are fish, and Paper does not roll for them first, see {@link SpawnWalk#NO_FISH}. */
    static final int MANY_FISH = 1 << 18;

    private static final MobCategory[] CATEGORIES = MobCategory.values();
    /** They have the rules WaterAnimal.checkSurfaceWaterAnimalSpawnRules or AgeableWaterCreature.checkSurfaceAgeableWaterCreatureSpawnRules. */
    private static final Set<EntityType<?>> SURFACE_WATER_ANIMALS = Set.of(EntityType.COD, EntityType.SALMON, EntityType.PUFFERFISH, EntityType.SQUID, EntityType.DOLPHIN);

    /**
     * @param maxSteps the longest walk of a pack, at least the 4 steps before a type is chosen
     * @param places   the kinds of blocks in which the types can spawn, 0 if there is no type
     * @param minY     no type can spawn below this height
     * @param maxY     no type can spawn above this height
     * @param range    if no type can spawn as far away from the players as attempts start, else null
     */
    public record Table(int maxSteps, int places, int minY, int maxY, @Nullable SpawnRange range) {
    }

    private final ServerLevel level;
    private final Registry<Biome> biomes;
    private final Registry<Structure> structures;

    // What the tables were made from. The objects are compared by identity, see visitInputs.
    private final List<Holder<Biome>> biomeHolders = new ArrayList<>();
    private final List<Holder<Structure>> structureHolders = new ArrayList<>();
    private final Set<WeightedRandomList<MobSpawnSettings.SpawnerData>> lists = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<EntityType<?>> types = Collections.newSetFromMap(new IdentityHashMap<>());
    private WeightedRandomList<?>[] listArray;
    private EntityType<?>[] typeArray;
    private List<Holder<Biome>> biomesWithFish = List.of();
    private Object[] inputs;
    private int seaLevel;
    private int stateGeneration; // SpawnStarts has copies of what depends on it
    private int animalMinY;
    private int animalMaxY;

    private final Table[] tables = new Table[CATEGORIES.length];
    private final Set<EntityType<?>> typesWithCost = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Reference2IntOpenHashMap<Object> categories = new Reference2IntOpenHashMap<>(); // of biomes and structures
    private int version;
    private boolean listsKnown;
    private boolean costsKnown;

    private static final Switch ROUND = Switch.of("spawntables.round", true);
    /** So many ticks takes a round over all inputs. */
    private static final int TURNS = 16;
    private int turn;
    private int next; // of inputs, during a check
    private boolean same;

    public SpawnTables(final ServerLevel level) {
        this.level = level;
        this.biomes = level.registryAccess().lookupOrThrow(Registries.BIOME);
        this.structures = level.registryAccess().lookupOrThrow(Registries.STRUCTURE);
        this.build();
    }

    /** Another number after each change of the tables. */
    int version() {
        return this.version;
    }

    boolean areListsKnown() {
        return this.listsKnown;
    }

    /** A bit per category for which the biome has mobs. Only if the lists are known. */
    int categoriesIn(final Holder<Biome> biome) {
        return this.categories.getInt(biome.value());
    }

    /** A bit per category for which the structure brings its own mobs. Only if the lists are known. */
    int categoriesIn(final Structure structure) {
        return this.categories.getInt(structure);
    }

    /** What the category can spawn, or null if a plugin decides that in a way that cannot be looked into. */
    public Table of(final MobCategory category) {
        return this.listsKnown ? this.tables[category.ordinal()] : null;
    }

    /** False proves that the type has no spawn cost in any biome. */
    public boolean mayHaveSpawnCost(final EntityType<?> type) {
        return !this.costsKnown || this.typesWithCost.contains(type);
    }

    /** Call this before using the tables, once per tick and after code that may have edited something. */
    public void update() {
        if (!this.isCurrent()) {
            this.build();
        }
    }

    private boolean isCurrent() {
        final int seaLevel = this.level.getSeaLevel();
        if (seaLevel != this.seaLevel || StateFacts.stateGeneration() != this.stateGeneration || this.animalMinY(seaLevel) != this.animalMinY || this.animalMaxY(seaLevel) != this.animalMaxY
            || this.biomes.size() != this.biomeHolders.size() || this.structures.size() != this.structureHolders.size()) {
            return false;
        }
        if (ROUND.on()) {
            final boolean same = this.isPartCurrent();
            if (Weft.VERIFY && same) {
                Verify.check("spawntables.round", this.isAllCurrent(), () -> "somebody has exchanged the spawns of a biome, a structure or a type");
            }
            return same;
        }
        return this.isAllCurrent();
    }

    private boolean isAllCurrent() {
        this.next = 0;
        this.same = true;
        this.visitInputs(input -> this.same &= this.inputs[this.next++] == input);
        return this.same;
    }

    /**
     * The generator and the tags in every tick, because both can change by themselves. Nothing in the server or in its API writes the others once it runs. So for a plugin that does it by
     * reflection there is only a slow round over them.
     */
    private boolean isPartCurrent() {
        final Object[] inputs = this.inputs;
        if (inputs[0] != this.level.getChunkSource().getGenerator()) {
            return false;
        }
        int next = inputs.length - this.biomesWithFish.size();
        final int fixed = next;
        for (final Holder<Biome> biome : this.biomesWithFish) {
            if (inputs[next++] != (Object)biome.is(BiomeTags.REDUCED_WATER_AMBIENT_SPAWNS)) {
                return false;
            }
        }
        this.turn = this.turn + 1 & TURNS - 1;
        for (int i = 1 + this.turn; i < fixed; i += TURNS) {
            if (inputs[i] != this.input(i - 1)) {
                return false;
            }
        }
        return true;
    }

    /** One of {@link #visitInputs}, counted from the first biome. */
    private Object input(int index) {
        final int biomes = 2 * this.biomeHolders.size();
        if (index < biomes) {
            final MobSpawnSettings settings = this.biomeHolders.get(index >> 1).value().getMobSettings();
            return (index & 1) == 0 ? settings.weft$spawners() : settings.weft$spawnCosts();
        }
        index -= biomes;
        if (index < this.structureHolders.size()) {
            return this.structureHolders.get(index).value().spawnOverrides();
        }
        index -= this.structureHolders.size();
        return index < this.listArray.length ? this.listArray[index].unwrap() : SpawnPlacements.weft$rules(this.typeArray[index - this.listArray.length]);
    }

    // a config reload writes into the same objects, so these two are compared by value
    private int animalMinY(final int seaLevel) {
        return this.level.paperConfig().entities.spawning.wateranimalSpawnHeight.minimum.or(seaLevel - 13);
    }

    private int animalMaxY(final int seaLevel) {
        return this.level.paperConfig().entities.spawning.wateranimalSpawnHeight.maximum.or(seaLevel);
    }

    /** Always visits the same number of objects as long as the holders, lists and types are the same. */
    private void visitInputs(final Consumer<Object> visitor) {
        visitor.accept(this.level.getChunkSource().getGenerator());
        for (final Holder<Biome> biome : this.biomeHolders) {
            final MobSpawnSettings settings = biome.value().getMobSettings();
            visitor.accept(settings.weft$spawners());
            visitor.accept(settings.weft$spawnCosts());
        }
        for (final Holder<Structure> structure : this.structureHolders) {
            visitor.accept(structure.value().spawnOverrides());
        }
        for (final WeightedRandomList<?> list : this.listArray) {
            visitor.accept(list.unwrap());
        }
        for (final EntityType<?> type : this.typeArray) {
            visitor.accept(SpawnPlacements.weft$rules(type));
        }
        for (final Holder<Biome> biome : this.biomesWithFish) { // tags can be loaded again
            visitor.accept(biome.is(BiomeTags.REDUCED_WATER_AMBIENT_SPAWNS));
        }
    }

    private void build() {
        ++this.version;
        this.stateGeneration = StateFacts.stateGeneration(); // before the states are read
        this.seaLevel = this.level.getSeaLevel();
        this.animalMinY = this.animalMinY(this.seaLevel);
        this.animalMaxY = this.animalMaxY(this.seaLevel);
        this.biomeHolders.clear();
        this.biomes.listElements().forEach(this.biomeHolders::add);
        this.structureHolders.clear();
        this.structures.listElements().forEach(this.structureHolders::add);

        this.listsKnown = usesServerLists(this.level.getChunkSource().getGenerator());
        this.costsKnown = true;
        this.typesWithCost.clear();
        for (final Holder<Biome> biome : this.biomeHolders) {
            final MobSpawnSettings settings = biome.value().getMobSettings();
            this.listsKnown &= isImmutable(settings.weft$spawners());
            this.costsKnown &= isImmutable(settings.weft$spawnCosts());
            this.typesWithCost.addAll(settings.weft$spawnCosts().keySet());
        }
        for (final Holder<Structure> structure : this.structureHolders) {
            this.listsKnown &= isImmutable(structure.value().spawnOverrides());
        }

        this.categories.clear();
        this.categories.defaultReturnValue(SpawnReach.ALL); // not registered, so anything is possible
        this.biomesWithFish = this.biomeHolders.stream().filter(biome -> !biome.value().getMobSettings().getMobs(MobCategory.WATER_AMBIENT).isEmpty()).toList();
        for (final Holder<Biome> biome : this.biomeHolders) {
            final MobSpawnSettings settings = biome.value().getMobSettings();
            this.categories.put(biome.value(), categoriesWith(settings::getMobs) | (this.costsKnown && settings.weft$spawnCosts().isEmpty() ? 0 : COSTS)
                | (biome.value().weft$mayFreeze(this.level.getMaxY(), this.seaLevel) ? FREEZES : 0)
                | (this.biomesWithFish.contains(biome) && !biome.is(BiomeTags.REDUCED_WATER_AMBIENT_SPAWNS) ? MANY_FISH : 0));
        }
        this.structureHolders.forEach(structure -> {
            final int categories = categoriesWith(category -> {
                final StructureSpawnOverride override = structure.value().spawnOverrides().get(category);
                return override == null ? WeightedRandomList.create() : override.spawns();
            });
            this.categories.put(structure.value(), categories | ((categories >> MobCategory.WATER_AMBIENT.ordinal() & 1) != 0 ? MANY_FISH : 0));
        });

        this.lists.clear();
        this.types.clear();
        for (final MobCategory category : CATEGORIES) {
            this.tables[category.ordinal()] = this.table(category);
        }
        this.listArray = this.lists.toArray(new WeightedRandomList<?>[0]);
        this.typeArray = this.types.toArray(new EntityType<?>[0]);
        final List<Object> inputs = new ArrayList<>();
        this.visitInputs(inputs::add);
        this.inputs = inputs.toArray();
    }

    private static int categoriesWith(final Function<MobCategory, WeightedRandomList<MobSpawnSettings.SpawnerData>> lists) {
        int categories = 0;
        for (final MobCategory category : CATEGORIES) {
            if (!lists.apply(category).isEmpty()) {
                categories |= 1 << category.ordinal();
            }
        }
        return categories;
    }

    private Table table(final MobCategory category) {
        final Set<WeightedRandomList<MobSpawnSettings.SpawnerData>> lists = Collections.newSetFromMap(new IdentityHashMap<>());
        for (final Holder<Biome> biome : this.biomeHolders) {
            lists.add(biome.value().getMobSettings().getMobs(category));
        }
        for (final Holder<Structure> structure : this.structureHolders) {
            final StructureSpawnOverride override = structure.value().spawnOverrides().get(category);
            if (override != null) {
                lists.add(override.spawns());
            }
        }
        if (category == MobCategory.MONSTER) {
            lists.add(NetherFortressStructure.FORTRESS_ENEMIES);
        }
        this.lists.addAll(lists);

        int maxSteps = 4;
        int places = 0;
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;
        double range = 0.0;
        for (final WeightedRandomList<MobSpawnSettings.SpawnerData> list : lists) {
            for (final MobSpawnSettings.SpawnerData data : list.unwrap()) {
                this.types.add(data.type);
                maxSteps = Math.max(maxSteps, data.maxCount);
                places |= place(SpawnPlacements.getPlacementType(data.type));
                range = Math.max(range, data.type.canSpawnFarFromPlayer() ? Double.POSITIVE_INFINITY : data.type.getCategory().getDespawnDistance());
                // the rules in force may be a plugin's
                final boolean serverRules = SpawnPlacements.weft$hasServerRules(data.type);
                if (serverRules && SURFACE_WATER_ANIMALS.contains(data.type)) {
                    minY = Math.min(minY, this.animalMinY);
                    maxY = Math.max(maxY, this.animalMaxY);
                } else if (serverRules && data.type == EntityType.GLOW_SQUID) {
                    minY = Integer.MIN_VALUE;
                    maxY = Math.max(maxY, this.seaLevel - 33); // GlowSquid.checkGlowSquidSpawnRules
                } else {
                    minY = Integer.MIN_VALUE;
                    maxY = Integer.MAX_VALUE;
                }
            }
        }
        return new Table(maxSteps, places, minY, maxY, SpawnRange.of(maxSteps, range));
    }

    private static int place(final SpawnPlacementType type) {
        return type == SpawnPlacementTypes.ON_GROUND ? GROUND
            : type == SpawnPlacementTypes.IN_WATER ? WATER
            : type == SpawnPlacementTypes.IN_LAVA ? LAVA
            : ANYWHERE;
    }

    /** Whether the generator takes its lists from the biomes and structures, as the server's generators do. */
    private static boolean usesServerLists(final ChunkGenerator generator) {
        final Class<?>[] arguments = {Holder.class, StructureManager.class, MobCategory.class, BlockPos.class};
        if (generator instanceof CustomChunkGenerator custom) { // the server's wrapper around a plugin's Bukkit generator
            return ClassInfo.declaredBy(generator.getClass(), CustomChunkGenerator.class, "getMobsAt", arguments) && usesServerLists(custom.getDelegate());
        }
        return ClassInfo.declaredBy(generator.getClass(), ChunkGenerator.class, "getMobsAt", arguments);
    }

    /** Then an unchanged map has unchanged contents. */
    private static boolean isImmutable(final Map<?, ?> map) {
        return map instanceof ImmutableMap || map.getClass() == Map.of().getClass();
    }
}
