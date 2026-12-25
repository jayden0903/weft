package weft.world;

import ca.spottedleaf.concurrentutil.util.Priority;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkTaskScheduler;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.NewChunkHolder;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.area.Here;

/**
 * Whether a block lies in a structure. A chunk only knows in which other chunk, up to 8 away, the structure begins, and that chunk knows the pieces. Where chunks come from the disk the other one
 * is often not loaded. Paper then loads it while the server thread waits, for every attempt to spawn a mob in a chunk with a trial chamber, an ancient city, a monument and so on: single ticks of
 * 20 to 150 ms, again and again as long as somebody stands there, because the chunk is let go at once.
 *
 * <p>Here the boxes of the pieces are kept, and the chunk that has them is loaded beside the server thread as soon as a chunk is there that points to it. Who asks before that waits as in Paper. The answer is the
 * same: structures do not change after their chunk was made. If the other chunk is loaded, it is asked like in Paper.</p>
 */
public final class StructureStarts {

    public static final Switch SWITCH = Switch.of("structurestarts", true);

    private static final int MOST = Integer.getInteger("weft.structurestarts.most", 4096);
    private static final int MOST_LOADS = 16; // at the same time
    private static final long NANOS = 200_000L; // per tick, after the first chunk

    private record Key(Structure structure, long chunk) {
    }

    /** The boxes of one start: the one around everything, then those of the pieces. Empty if there is no valid start. */
    private static final class Known {

        private final int[] boxes;
        private volatile int used;

        private Known(final @Nullable StructureStart start, final int used) {
            this.used = used;
            if (start == null || !start.isValid()) {
                this.boxes = new int[0];
                return;
            }
            final List<StructurePiece> pieces = start.getPieces();
            this.boxes = new int[6 + 6 * pieces.size()];
            this.set(0, start.getBoundingBox());
            for (int i = 0; i < pieces.size(); ++i) {
                this.set(6 + 6 * i, pieces.get(i).getBoundingBox());
            }
        }

        private void set(final int at, final BoundingBox box) {
            this.boxes[at] = box.minX();
            this.boxes[at + 1] = box.maxX();
            this.boxes[at + 2] = box.minZ();
            this.boxes[at + 3] = box.maxZ();
            this.boxes[at + 4] = box.minY();
            this.boxes[at + 5] = box.maxY();
        }

        private boolean isInside(final BlockPos pos, final boolean piece) {
            final int[] boxes = this.boxes;
            final int x = pos.getX();
            final int y = pos.getY();
            final int z = pos.getZ();
            for (int at = piece ? 6 : 0, end = piece ? boxes.length : Math.min(6, boxes.length); at < end; at += 6) {
                if (x >= boxes[at] && x <= boxes[at + 1] && z >= boxes[at + 2] && z <= boxes[at + 3] && y >= boxes[at + 4] && y <= boxes[at + 5]) {
                    return true;
                }
            }
            return false;
        }
    }

    private final ServerLevel level;
    /** Any thread: with areas several ones let mobs spawn. */
    private final Map<Key, Known> known = new ConcurrentHashMap<>();
    /** Structures without mobs of their own that somebody has asked for, for example an advancement. */
    private final Set<Structure> asked = ConcurrentHashMap.newKeySet();

    // server thread
    private final ArrayDeque<LevelChunk> arrived = new ArrayDeque<>();
    private final LongOpenHashSet loading = new LongOpenHashSet();

    public StructureStarts(final ServerLevel level) {
        this.level = level;
    }

    /** Whether one of these starts, which a chunk points to, has the block in one of its pieces or in the box around all of them. */
    public boolean isInside(final Structure structure, final LongSet chunks, final BlockPos pos, final boolean piece) {
        boolean inside = false;
        for (final LongIterator iterator = chunks.iterator(); iterator.hasNext();) { // to the end, like Paper: the next one asks for all of them again
            inside |= this.isInside(structure, iterator.nextLong(), pos, piece);
        }
        return inside;
    }

    /** {@code StructureManager.getStructureWithPieceAt(pos, structures).isValid()} */
    public boolean isInside(final Predicate<Holder<Structure>> structures, final BlockPos pos) {
        final Map<Structure, LongSet> references = this.level.getChunk(pos.getX() >> 4, pos.getZ() >> 4, ChunkStatus.STRUCTURE_REFERENCES).getAllReferences();
        if (references.isEmpty()) {
            return false;
        }
        final Registry<Structure> registry = this.level.registryAccess().lookupOrThrow(Registries.STRUCTURE);
        boolean inside = false;
        for (final Map.Entry<Structure, LongSet> entry : references.entrySet()) {
            final Holder<Structure> holder = registry.get(registry.getId(entry.getKey())).orElse(null);
            if (holder != null && structures.test(holder)) {
                inside |= this.isInside(entry.getKey(), entry.getValue(), pos, true);
            }
        }
        return inside;
    }

    private boolean isInside(final Structure structure, final long chunk, final BlockPos pos, final boolean piece) {
        final ChunkAccess loaded = this.loaded(chunk);
        if (loaded != null) {
            final boolean inside = isInside(loaded.getStartForStructure(structure), pos, piece);
            if (Weft.VERIFY) {
                final Known kept = this.known.get(new Key(structure, chunk));
                if (kept != null) {
                    Verify.check("structurestarts", kept.isInside(pos, piece) == inside, () -> structure + " at " + pos);
                }
            }
            return inside;
        }
        final Key key = new Key(structure, chunk);
        Known known = this.known.get(key);
        if (known == null) {
            if (structure.spawnOverrides().isEmpty()) {
                this.asked.add(structure);
            }
            known = new Known(this.load(chunk).getStartForStructure(structure), this.now());
            this.known.put(key, known);
        } else {
            known.used = this.now();
            if (Weft.VERIFY && !Here.onAreaThread()) {
                final boolean kept = known.isInside(pos, piece);
                Verify.check("structurestarts", kept == isInside(this.load(chunk).getStartForStructure(structure), pos, piece), () -> structure + " at " + pos);
            }
        }
        return known.isInside(pos, piece);
    }

    private static boolean isInside(final @Nullable StructureStart start, final BlockPos pos, final boolean piece) {
        if (start == null || !start.isValid()) {
            return false;
        }
        if (!piece) {
            return start.getBoundingBox().isInside(pos);
        }
        for (final StructurePiece part : start.getPieces()) {
            if (part.getBoundingBox().isInside(pos)) {
                return true;
            }
        }
        return false;
    }

    private int now() {
        return this.level.getServer().getTickCount();
    }

    /** Paper's way: waits for it. */
    private ChunkAccess load(final long chunk) {
        return this.level.getChunk(CoordinateUtils.getChunkX(chunk), CoordinateUtils.getChunkZ(chunk), ChunkStatus.STRUCTURE_STARTS);
    }

    private @Nullable ChunkAccess loaded(final long chunk) {
        final NewChunkHolder holder = this.level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(chunk);
        return holder == null ? null : holder.getChunkIfPresent(ChunkStatus.STRUCTURE_STARTS);
    }

    private boolean isWanted(final Structure structure) {
        return !structure.spawnOverrides().isEmpty() || this.asked.contains(structure);
    }

    /** A chunk is there. Mobs can spawn in it as soon as its neighbours are there too. */
    public void arrived(final LevelChunk chunk) {
        if (!SWITCH.on() || Here.onAreaThread() || chunk.getAllReferences().isEmpty()) {
            return;
        }
        this.arrived.add(chunk);
    }

    /** Once per tick, server thread. */
    public void tick() {
        if (this.arrived.isEmpty()) {
            return;
        }
        final long until = System.nanoTime() + NANOS;
        do {
            final LevelChunk chunk = this.arrived.peek();
            if (chunk.loaded) { // else it has gone already
                for (final Map.Entry<Structure, LongSet> entry : chunk.getAllReferences().entrySet()) {
                    if (!entry.getValue().isEmpty() && this.isWanted(entry.getKey()) && !this.prepare(entry.getKey(), entry.getValue())) {
                        return; // enough for now, with this chunk again in the next tick
                    }
                }
            }
            this.arrived.poll();
        } while (!this.arrived.isEmpty() && System.nanoTime() < until);
        if (this.known.size() > MOST) {
            this.forget();
        }
    }

    private boolean prepare(final Structure structure, final LongSet chunks) {
        for (final LongIterator iterator = chunks.iterator(); iterator.hasNext();) {
            final long chunk = iterator.nextLong();
            final Known known = this.known.get(new Key(structure, chunk));
            if (known != null) {
                known.used = this.now();
                continue;
            }
            if (this.loading.contains(chunk)) {
                continue;
            }
            final ChunkAccess loaded = this.loaded(chunk);
            if (loaded != null) {
                // it may be gone when somebody asks
                this.known.put(new Key(structure, chunk), new Known(loaded.getStartForStructure(structure), this.now()));
                continue;
            }
            if (this.loading.size() >= MOST_LOADS) {
                return false;
            }
            this.loading.add(chunk);
            final ChunkTaskScheduler scheduler = this.level.moonrise$getChunkTaskScheduler();
            scheduler.scheduleChunkLoad(CoordinateUtils.getChunkX(chunk), CoordinateUtils.getChunkZ(chunk), ChunkStatus.STRUCTURE_STARTS, true, Priority.HIGH, access -> {
                this.loading.remove(chunk);
                if (access == null) {
                    return; // the server stops
                }
                this.known.put(new Key(structure, chunk), new Known(access.getStartForStructure(structure), this.now()));
                for (final Map.Entry<Structure, StructureStart> start : access.getAllStarts().entrySet()) {
                    if (start.getKey() != structure && this.isWanted(start.getKey())) {
                        this.known.put(new Key(start.getKey(), chunk), new Known(start.getValue(), this.now()));
                    }
                }
            });
        }
        return true;
    }

    /** The half that nobody has asked for the longest time. */
    private void forget() {
        final List<Integer> ages = new ArrayList<>(this.known.size());
        for (final Known known : this.known.values()) {
            ages.add(known.used);
        }
        Collections.sort(ages);
        final int limit = ages.get(ages.size() / 2);
        this.known.values().removeIf(known -> known.used - limit <= 0);
    }
}
