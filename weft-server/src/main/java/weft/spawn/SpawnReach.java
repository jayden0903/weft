package weft.spawn;

import ca.spottedleaf.moonrise.common.list.ReferenceList;
import java.util.concurrent.atomic.AtomicInteger;
import javax.annotation.Nullable;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.levelgen.structure.Structure;
import weft.Switch;
import weft.world.TickTable;

/**
 * Which mob categories the biomes and structures around a chunk have mobs for. Most spawn attempts are for categories like the
 * axolotls, whose cap never fills because no cave of theirs is near: each one walks around and then finds an empty list.
 *
 * <p>A walk chooses its type within the first four steps of a pack, so at most 20 blocks from the start, and the biome of a
 * block comes from at most 5 blocks further away. All of that is within two chunks. Without a type an attempt has no
 * effect, not even PreCreatureSpawnEvent.</p>
 *
 * <p>Two numbers per chunk, a bit per category: what the chunk itself has, and the union with its neighbours. Whatever is not
 * known counts as "all categories", so nothing here has to be up to date at once, except that a known number must never
 * miss a category. Loading, unloading and every change through the server's code make the numbers unknown.
 * Some plugins write biomes into the sections without the server's code: that is noticed when it is the chunk's turn in a slow
 * round over all chunks, after half a minute with 20 players.</p>
 */
public final class SpawnReach {

    public static final Switch SWITCH = Switch.of("spawnreach", true);

    /** All categories, and it is worth looking again. */
    public static final int UNKNOWN = -1;
    /** All categories, until something changes. */
    static final int ALL = Integer.MAX_VALUE;

    private static final int AXOLOTLS = 1 << MobCategory.AXOLOTLS.ordinal();
    private static final int FISH = 1 << MobCategory.WATER_AMBIENT.ordinal();
    private static final int CHUNKS = 2;
    // Limits, so that no tick gets long when many chunks are new. Until their turn comes they are only slower.
    private static final int LOOKS_PER_TICK = 32; // at one chunk
    private static final int UNIONS_PER_TICK = 128;
    private static final int CHECKS_PER_TICK = 8;

    /** Counts the calls of {@link #changed}. Biomes change so rarely that all levels can look through their chunks then. */
    private static final AtomicInteger CHANGES = new AtomicInteger();

    private final ServerLevel level;
    private final SpawnTables tables;
    private int seenChanges;
    private int looksLeft;
    private int unionsLeft;
    private boolean checked; // checkSome has run for the next tick
    private int nextCheck;
    private int round;
    private SpawnLayers lookedAt;

    /** Null for the whole level. Else that of an area, with limits of its own for each tick. Then {@link #update} is called only for the one of the level. */
    @Nullable
    private final TickTable ofArea;
    @Nullable
    private final weft.world.SlowRound checks;

    SpawnReach(final ServerLevel level, final SpawnTables tables, @Nullable final TickTable ofArea) {
        this.level = level;
        this.tables = tables;
        this.ofArea = ofArea;
        this.checks = ofArea == null ? null : new weft.world.SlowRound();
    }

    /** Once per tick, before the first {@link #around}. The tables must be up to date. */
    void tick() {
        this.looksLeft = LOOKS_PER_TICK;
        this.unionsLeft = UNIONS_PER_TICK;
        if (!this.checked) {
            this.checkSome();
        }
        this.checked = false;
    }

    /** Does the look of the next tick at some chunks now, see {@link weft.world.Pause}. */
    void checkAhead() {
        if (!this.checked) {
            this.checkSome();
            this.checked = true;
        }
    }

    private void checkSome() {
        final ReferenceList<ServerChunkCache.ChunkAndHolder> chunks = this.level.moonrise$getPlayerTickingChunks();
        final int size = this.ofArea == null ? chunks.size() : this.ofArea.size();
        for (int i = this.checks == null ? Math.min(CHECKS_PER_TICK, size) : this.checks.take(this.level, CHECKS_PER_TICK, size); i > 0; --i) {
            this.nextCheck = this.nextCheck + 1 < size ? this.nextCheck + 1 : 0;
            final LevelChunk chunk = this.ofArea == null ? chunks.getUnchecked(this.nextCheck).chunk() : this.ofArea.chunk(this.nextCheck);
            this.round += this.nextCheck == 0 ? 1 : 0;
            if (!(weft.world.Touched.forSpawns(chunk) | weft.world.Touched.all(this.round, this.nextCheck))) {
                continue;
            }
            if (chunk.weft$spawnsVersion == this.tables.version() && chunk.weft$spawnsHere != UNKNOWN
                && (chunk.weft$spawnsHere != this.look(chunk) || !chunk.weft$layersHere.equals(this.lookedAt))) {
                this.lookAgain(chunk);
            }
        }
    }

    private void lookAgain(final LevelChunk chunk) {
        forget(this.level, chunk.locX, chunk.locZ);
        if (this.level.weft$mobLedger != null) {
            this.level.weft$mobLedger.biomesChanged();
        }
    }

    /** Whenever other code may have run. */
    void update() {
        final int changes = CHANGES.get();
        if (this.seenChanges == changes || this.ofArea != null) {
            return;
        }
        this.seenChanges = changes;
        for (final ServerChunkCache.ChunkAndHolder holder : this.level.moonrise$getLoadedChunks()) {
            final LevelChunk chunk = holder.chunk();
            if (chunk.weft$spawnsChanged) {
                chunk.weft$spawnsChanged = false; // before anybody looks at the chunk again
                this.lookAgain(chunk);
            }
        }
    }

    /** Call this after changing the biomes or structures of a loaded chunk. Any thread. */
    public static void changed(final LevelChunk chunk) {
        chunk.weft$spawnsChanged = true;
        CHANGES.incrementAndGet();
    }

    /**
     * Makes everything unknown that this chunk is part of. Call it after adding the chunk to the full chunks or removing it:
     * a chunk can come back as the same object, with changes from the time when it was in no list.
     */
    public static void forget(final ServerLevel level, final int chunkX, final int chunkZ) {
        final LevelChunk chunk = level.weft$chunk(chunkX, chunkZ);
        if (chunk != null) {
            chunk.weft$spawnsHere = UNKNOWN;
        }
        for (int z = chunkZ - CHUNKS; z <= chunkZ + CHUNKS; ++z) {
            for (int x = chunkX - CHUNKS; x <= chunkX + CHUNKS; ++x) {
                final LevelChunk neighbour = level.weft$chunk(x, z);
                if (neighbour != null) {
                    neighbour.weft$spawnsAround = UNKNOWN;
                    if (neighbour.weft$table != null) {
                        neighbour.weft$table.reachChanged(neighbour);
                    }
                }
            }
        }
    }

    /** What the chunk itself has, looked up now if necessary. */
    int here(final LevelChunk chunk) {
        this.checkVersion(chunk);
        if (chunk.weft$spawnsHere == UNKNOWN) {
            this.learn(chunk);
        }
        return chunk.weft$spawnsHere;
    }

    private void learn(final LevelChunk chunk) {
        chunk.weft$spawnsHere = this.look(chunk);
        chunk.weft$layersHere = this.lookedAt;
    }

    /**
     * The layers around a chunk.
     *
     * @param around what {@link #around} said about it
     */
    public static SpawnLayers layers(final int around, final LevelChunk chunk) {
        return around == UNKNOWN ? SpawnLayers.ALL : chunk.weft$layersAround;
    }

    /** False if {@link #around} would not find out more in this tick. */
    public boolean mayLook() {
        return this.unionsLeft > 0 && this.looksLeft > 0;
    }

    /** A clear bit proves that no attempt of this category that starts in the chunk finds a type. */
    public int around(final LevelChunk chunk) {
        this.checkVersion(chunk);
        if (chunk.weft$spawnsAround == UNKNOWN && this.unionsLeft > 0) {
            --this.unionsLeft;
            chunk.weft$spawnsAround = this.union(chunk);
        }
        return chunk.weft$spawnsAround;
    }

    private void checkVersion(final LevelChunk chunk) {
        if (chunk.weft$spawnsVersion != this.tables.version()) {
            chunk.weft$spawnsVersion = this.tables.version();
            chunk.weft$spawnsHere = UNKNOWN;
            chunk.weft$spawnsAround = UNKNOWN;
        }
    }

    private int union(final LevelChunk chunk) {
        int union = 0;
        long axolotls = 0L;
        long fish = 0L;
        long manyFish = 0L;
        for (int z = chunk.locZ - CHUNKS; z <= chunk.locZ + CHUNKS; ++z) {
            for (int x = chunk.locX - CHUNKS; x <= chunk.locX + CHUNKS; ++x) {
                final LevelChunk neighbour = this.level.weft$chunk(x, z);
                if (neighbour == null) {
                    chunk.weft$layersAround = SpawnLayers.ALL;
                    return ALL; // the generator says which biomes are there
                }
                this.checkVersion(neighbour);
                if (neighbour.weft$spawnsHere == UNKNOWN) {
                    if (this.looksLeft == 0) {
                        return UNKNOWN;
                    }
                    --this.looksLeft;
                    this.learn(neighbour);
                }
                union |= neighbour.weft$spawnsHere;
                axolotls |= neighbour.weft$layersHere.axolotls();
                fish |= neighbour.weft$layersHere.fish();
                manyFish |= neighbour.weft$layersHere.manyFish();
            }
        }
        chunk.weft$layersAround = SpawnLayers.of(axolotls, fish, manyFish).reachable();
        return union;
    }

    /** Also writes {@link #lookedAt}. */
    private int look(final LevelChunk chunk) {
        this.lookedAt = SpawnLayers.ALL;
        if (!this.tables.areListsKnown()) {
            return ALL;
        }
        long axolotls = 0L;
        long fish = 0L;
        long manyFish = 0L;
        long layer = chunk.getSections().length < Long.SIZE ? 1L : -1L;
        int categories = 1 << MobCategory.MONSTER.ordinal(); // blocks of a fortress decide about these
        for (final LevelChunkSection section : chunk.getSections()) {
            final Palette<Holder<Biome>> biomes = section.weft$biomePalette();
            if (biomes == null) {
                return ALL;
            }
            int inSection = 0;
            for (int id = 0; id < biomes.getSize(); ++id) {
                inSection |= this.tables.categoriesIn(biomes.valueFor(id));
            }
            axolotls |= (inSection & AXOLOTLS) != 0 ? layer : 0L;
            fish |= (inSection & FISH) != 0 ? layer : 0L;
            manyFish |= (inSection & SpawnTables.MANY_FISH) != 0 ? layer : 0L;
            categories |= inSection;
            layer = layer == -1L ? layer : layer << 1;
        }
        for (final Structure structure : chunk.getAllReferences().keySet()) {
            final int inStructure = this.tables.categoriesIn(structure);
            axolotls |= (inStructure & AXOLOTLS) != 0 ? -1L : 0L;
            fish |= (inStructure & FISH) != 0 ? -1L : 0L;
            manyFish |= (inStructure & SpawnTables.MANY_FISH) != 0 ? -1L : 0L;
            categories |= inStructure;
        }
        this.lookedAt = SpawnLayers.of(axolotls, fish, manyFish);
        return categories;
    }
}
