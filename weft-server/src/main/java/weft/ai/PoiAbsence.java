package weft.ai;

import ca.spottedleaf.moonrise.patches.chunk_system.level.poi.PoiChunk;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import io.papermc.paper.util.PoiAccess;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiSection;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.level.ChunkPos;
import weft.Verify;
import weft.Weft;
import weft.entity.ClassInfo;

/**
 * Remembers around which chunks no point of interest of a kind is free, so that a villager without a bed, bell or job does
 * not walk through a thousand sections every second to find nothing again.
 *
 * <p>{@code AcquirePoi} searches 48 blocks around the villager. That is 3 chunks, so the 7 x 7 chunks it can look at depend
 * only on the villager's chunk, and all villagers there share the answer. It is asked again after any change to the points
 * of interest around ({@link #changed}), or to tags. Any tick thread may ask and report.</p>
 */
public final class PoiAbsence {

    private static final int RANGE = 48;
    private static final int CHUNKS = RANGE >> 4;
    /** A plugin can change the maps of a {@code PoiSection} without telling. After this many ticks the answer is found again. */
    private static final int MAX_AGE = 400;
    private static final int MAX_ENTRIES = 4096;
    private static final VarHandle CHANGES = MethodHandles.arrayElementVarHandle(int[].class);

    private record Entry(int changes, int tagGeneration, long time, boolean none) {
    }

    private final PoiManager manager;
    private final Map<Predicate<?>, Long2ObjectOpenHashMap<Entry>> entries = new IdentityHashMap<>();
    private int size;
    /** How often something changed, per region of 8 x 8 chunks; regions far apart share a counter. */
    private final int[] changes = new int[1024];

    public PoiAbsence(final PoiManager manager) {
        this.manager = manager;
    }

    private static int region(final int regionX, final int regionZ) {
        return (regionX & 31) << 5 | regionZ & 31;
    }

    /** A point of interest came, went, or was taken or released, or the chunk was loaded. */
    public void changed(final int chunkX, final int chunkZ) {
        CHANGES.getAndAdd(this.changes, region(chunkX >> 3, chunkZ >> 3), 1); // regions of two areas can share a counter
    }

    /** The counters only grow, so an equal sum means that none of them changed. */
    private int changesAround(final int chunkX, final int chunkZ) {
        int sum = 0;
        for (int x = chunkX - CHUNKS >> 3; x <= chunkX + CHUNKS >> 3; ++x) {
            for (int z = chunkZ - CHUNKS >> 3; z <= chunkZ + CHUNKS >> 3; ++z) {
                sum += this.changes[region(x, z)];
            }
        }
        return sum;
    }

    /** True only if a search for a free point of interest within 48 blocks finds none, without asking for any position. */
    public boolean nothingFree(final Predicate<Holder<PoiType>> type, final BlockPos center, final long time) {
        if (!ClassInfo.of(type.getClass()).serverClass()) {
            return false;
        }
        final int chunkX = center.getX() >> 4;
        final int chunkZ = center.getZ() >> 4;
        final long key = ChunkPos.asLong(chunkX, chunkZ);
        final int changes = this.changesAround(chunkX, chunkZ);
        final int generation = StateFacts.tagGeneration();
        final Entry known;
        synchronized (this.entries) {
            known = this.entries.computeIfAbsent(type, ignored -> new Long2ObjectOpenHashMap<>()).get(key);
        }
        final boolean none;
        if (known != null && known.changes == changes && known.tagGeneration == generation && time >= known.time && time - known.time < MAX_AGE) {
            none = known.none;
        } else {
            none = this.search(type, chunkX, chunkZ); // without the lock, so others can ask meanwhile
            synchronized (this.entries) {
                final Long2ObjectOpenHashMap<Entry> chunks = this.entries.get(type);
                if (chunks.put(key, new Entry(changes, generation, time, none)) == null && ++this.size > MAX_ENTRIES) {
                    this.entries.values().forEach(Long2ObjectOpenHashMap::clear);
                    this.size = 0;
                }
            }
        }
        if (none && Weft.VERIFY) {
            this.verify(type, center);
        }
        return none;
    }

    private boolean search(final Predicate<Holder<PoiType>> type, final int centerX, final int centerZ) {
        final ServerLevel level = this.manager.moonrise$getWorld();
        final ChunkHolderManager chunks = level.moonrise$getChunkTaskScheduler().chunkHolderManager;
        for (int chunkZ = centerZ - CHUNKS; chunkZ <= centerZ + CHUNKS; ++chunkZ) {
            for (int chunkX = centerX - CHUNKS; chunkX <= centerX + CHUNKS; ++chunkX) {
                final PoiChunk chunk = chunks.getPoiChunkIfLoaded(chunkX, chunkZ, true);
                if (chunk == null) {
                    continue;
                }
                for (int section = level.getMinSectionY(); section <= level.getMaxSectionY(); ++section) {
                    if (hasFree(chunk.getSection(section), type)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean hasFree(final PoiSection section, final Predicate<Holder<PoiType>> type) {
        if (section == null || section.getData().isEmpty()) {
            return false;
        }
        for (final Map.Entry<Holder<PoiType>, Set<PoiRecord>> records : section.getData().entrySet()) {
            if (type.test(records.getKey())) {
                for (final PoiRecord record : records.getValue()) {
                    if (PoiManager.Occupancy.HAS_SPACE.getTest().test(record)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private void verify(final Predicate<Holder<PoiType>> type, final BlockPos center) {
        final int[] asked = new int[1];
        final ArrayList<com.mojang.datafixers.util.Pair<Holder<PoiType>, BlockPos>> found = new ArrayList<>();
        PoiAccess.findNearestPoiPositions(this.manager, type, pos -> {
            ++asked[0];
            return true;
        }, center, RANGE, RANGE * RANGE, PoiManager.Occupancy.HAS_SPACE, false, 5, found);
        Verify.check("poi.absence", found.isEmpty() && asked[0] == 0, () -> found + " around " + center.toShortString());
    }
}
