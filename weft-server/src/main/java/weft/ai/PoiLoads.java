package weft.ai;

import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import weft.Switch;
import weft.area.Areas;
import weft.area.Gate;

/**
 * Searches for all points of interest around a place, also in chunks that are not loaded: at night a villager without a bed of his own who sees one, within 48 blocks, that is 81 chunks, a raid within 64, that is 121.
 * The chunk system reads the points of one chunk after the other, and the tick stands still all the time: a third of a second and more while the workers are busy with the land of players who have just
 * joined. Here all that are missing are read beside each other, and it waits once.
 */
public final class PoiLoads {

    private static final Switch TOGETHER = Switch.of("poi.together", true);
    private static final Switch LATER = Switch.of("poi.later", true);
    /** Ticks after which a search waits for a chunk that it has asked for. */
    private static final int PATIENCE = 60;
    /** Ticks after which it is asked for again. The chunk system keeps it a little longer. */
    private static final int KEPT = 90;
    private static final int MANY_ASKED = 1 << 12;

    private final ServerLevel level;
    /** Chunks that are read beside the tick, with the tick in which that began. By all threads that search. */
    private final Long2IntOpenHashMap asked = new Long2IntOpenHashMap();

    public PoiLoads(final ServerLevel level) {
        this.level = level;
    }

    /** The chunks of a square, all of them with their points of interest loaded, in the order of {@link ChunkPos#rangeClosed}. */
    public Stream<ChunkPos> square(final ChunkPos center, final int radius) {
        Gate.looksAtPoints();
        final ChunkHolderManager chunks = this.level.moonrise$getChunkTaskScheduler().chunkHolderManager;
        final List<ChunkPos> found = new ArrayList<>((2 * radius + 1) * (2 * radius + 1));
        final List<ChunkPos> missing = new ArrayList<>(0);
        ChunkPos.rangeClosed(center, radius).forEach(pos -> {
            if (chunks.getPoiChunkIfLoaded(pos.x, pos.z, true) == null) {
                missing.add(pos);
            }
            found.add(pos);
        });
        if (missing.size() > 1 && TOGETHER.on()) {
            Gate.outside(weft.area.Cause.POI);
            chunks.weft$loadPoiChunks(missing);
        }
        return found.stream();
    }

    /**
     * With areas, before a search that can also be made in a later tick: whether something for it still has to come from the disk. Then it is read beside the tick, and nobody stands still for it.
     * Without areas the tick waits as in Paper.
     */
    public boolean comesLater(final BlockPos center, final int distance) {
        if (!Areas.ENABLED || !LATER.on()) {
            return false;
        }
        Gate.looksAtPoints();
        final ChunkHolderManager chunks = this.level.moonrise$getChunkTaskScheduler().chunkHolderManager;
        final int radius = Math.floorDiv(distance, 16) + 1; // as in PoiManager.getInSquare
        final int middleX = center.getX() >> 4;
        final int middleZ = center.getZ() >> 4;
        final int now = MinecraftServer.currentTick;
        List<ChunkPos> unasked = null;
        boolean later = false;
        for (int z = middleZ - radius; z <= middleZ + radius; ++z) {
            for (int x = middleX - radius; x <= middleX + radius; ++x) {
                if (chunks.weft$hasPoiData(x, z)) {
                    continue;
                }
                final int age;
                synchronized (this.asked) {
                    age = now - this.asked.getOrDefault(ChunkPos.asLong(x, z), now - KEPT);
                    if (age >= KEPT) {
                        this.asked.put(ChunkPos.asLong(x, z), now);
                    }
                }
                if (age >= KEPT) {
                    if (unasked == null) {
                        unasked = new ArrayList<>();
                    }
                    unasked.add(new ChunkPos(x, z));
                } else if (age >= PATIENCE) {
                    continue; // the search waits for it
                }
                later = true;
            }
        }
        if (unasked != null) {
            Gate.outside(weft.area.Cause.POI);
            unasked.forEach(pos -> chunks.weft$readPoiAhead(pos.x, pos.z));
            synchronized (this.asked) {
                if (this.asked.size() > MANY_ASKED) {
                    this.asked.values().removeIf(tick -> now - tick >= KEPT);
                }
            }
        }
        return later;
    }
}
