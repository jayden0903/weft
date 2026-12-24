package weft.skript;

import ca.spottedleaf.moonrise.patches.chunk_system.entity.ChunkSystemEntity;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.ChunkEntitySlices;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

/**
 * Where the players of a level are, in the order in which a search among all entities comes to them. A script that asks for the
 * players around every player asks 200 times before any entity gets into another section. So the second question makes this list,
 * and all others are answered from it. Only for the main thread.
 *
 * <p>It is only reachable weakly between two questions, so nobody is held by it.</p>
 */
final class PlayersNear {

    private static WeakReference<PlayersNear> last = new WeakReference<>(null);
    private static WeakReference<EntityLookup> asked = new WeakReference<>(null);
    private static int askedAt;

    private final EntityLookup lookup;
    /** {@link EntityLookup#weft$movesBefore} then. */
    private final int moves;
    private final ChunkEntitySlices[] chunks;
    private final int[] x;
    private final int[] z;
    /** Where the players of a chunk begin, and at the end how many there are. */
    private final int[] from;
    private final Player[] players;
    private final int[] sections;

    private PlayersNear(final EntityLookup lookup, final int moves) {
        this.lookup = lookup;
        this.moves = moves;
        final LongOpenHashSet seen = new LongOpenHashSet();
        final LongArrayList places = new LongArrayList();
        lookup.weft$forAll(entity -> {
            if (entity instanceof Player) {
                final ChunkSystemEntity at = (ChunkSystemEntity) entity;
                final long place = key(at.moonrise$getSectionX(), at.moonrise$getSectionZ());
                if (seen.add(place)) {
                    places.add(place);
                }
            }
        });
        places.sort(null);
        final int count = places.size();
        this.chunks = new ChunkEntitySlices[count];
        this.x = new int[count];
        this.z = new int[count];
        this.from = new int[count + 1];
        final List<Player> found = new ArrayList<>();
        final it.unimi.dsi.fastutil.ints.IntArrayList sections = new it.unimi.dsi.fastutil.ints.IntArrayList();
        for (int i = 0; i < count; ++i) {
            final long place = places.getLong(i);
            this.x[i] = x(place);
            this.z[i] = z(place);
            this.from[i] = found.size();
            this.chunks[i] = lookup.getChunk(this.x[i], this.z[i]);
            if (this.chunks[i] != null) {
                this.chunks[i].weft$players(found, sections);
            }
        }
        this.from[count] = found.size();
        this.players = found.toArray(new Player[0]);
        this.sections = sections.toIntArray();
    }

    // a search goes from region to region, 32 chunks wide, and there from chunk to chunk; z comes before x in both

    private static final int HALF = 1 << 24;

    private static long key(final int x, final int z) {
        final long low = (long) (z & 31) << 5 | x & 31;
        return (long) ((z >> 5) + HALF) << 36 | (long) ((x >> 5) + HALF) << 10 | low;
    }

    private static int x(final long key) {
        return (int) ((key >>> 10 & (1 << 26) - 1) - HALF) << 5 | (int) (key & 31);
    }

    private static int z(final long key) {
        return (int) ((key >>> 36) - HALF) << 5 | (int) (key >>> 5 & 31);
    }

    /** All players whose boxes touch this one, null if the server has to look for them. */
    static List<Entity> in(final EntityLookup lookup, final AABB box) {
        final int moves = lookup.weft$movesBefore();
        if ((moves & 1) != 0) {
            return null;
        }
        PlayersNear all = last.get();
        if (all == null || all.lookup != lookup || all.moves != moves) {
            if (!asked.refersTo(lookup)) {
                asked = new WeakReference<>(lookup);
                askedAt = moves;
                return null;
            }
            if (askedAt != moves) {
                askedAt = moves;
                return null;
            }
            all = new PlayersNear(lookup, moves);
            last = new WeakReference<>(all);
        }
        return all.find(box);
    }

    private List<Entity> find(final AABB box) {
        // as wide as the search among all entities
        final int minX = Mth.floor(box.minX) - 2 >> 4;
        final int minZ = Mth.floor(box.minZ) - 2 >> 4;
        final int maxX = Mth.floor(box.maxX) + 2 >> 4;
        final int maxZ = Mth.floor(box.maxZ) + 2 >> 4;
        final int minY = Mth.floor(box.minY - 2.0) >> 4;
        final int maxY = Mth.floor(box.maxY + 2.0) >> 4;
        final List<Entity> found = new ArrayList<>();
        for (int i = 0; i < this.chunks.length; ++i) {
            if (this.x[i] < minX || this.x[i] > maxX || this.z[i] < minZ || this.z[i] > maxZ) {
                continue;
            }
            final ChunkEntitySlices chunk = this.chunks[i];
            if (chunk == null || !chunk.status.isOrAfter(FullChunkStatus.FULL)) {
                continue;
            }
            final int low = Mth.clamp(minY, chunk.minSection, chunk.maxSection);
            final int high = Mth.clamp(maxY, chunk.minSection, chunk.maxSection);
            for (int at = this.from[i], end = this.from[i + 1]; at < end; ++at) {
                if (this.sections[at] >= low && this.sections[at] <= high && this.players[at].getBoundingBox().intersects(box)) {
                    found.add(this.players[at]);
                }
            }
        }
        return found;
    }
}
