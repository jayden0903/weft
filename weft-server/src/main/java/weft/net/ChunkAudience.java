package weft.net;

import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.common.misc.NearbyPlayers;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerPlayer;
import weft.Switch;

/**
 * Who can see the entities of one chunk, for every tracking range that they have. Used where at least {@link #CROWD}
 * players are near; with fewer, {@link TrackedViewers} remembers the margin of each entity.
 *
 * <p>For a range, a player is in one of three groups, decided by his cell of {@link ViewTracker#CELL} blocks: in range from
 * every point of the chunk, out of range from every point, or at the edge. Only for the last group the distance to the entity
 * counts. So the group changes only when the player enters another cell, and an entity in a chunk that is at nobody's edge
 * needs one comparison.</p>
 *
 * <p>{@link NearbyPlayers} and the chunk loader report who comes near and to whom the chunk is sent. Moves are read from the
 * log of the {@link ViewTracker} when somebody asks. All of it is written by the thread that owns the chunk, only {@link #look} also by others. While
 * several threads run the tracker of a level ({@link ViewTracker#shared}) the first who asks in this tick brings it up to date under a lock; after that it stays as it is until they are done.</p>
 *
 * <p>If a player of another area can see the chunk, this is of no use: his area does not tell what he does. Then Paper's loop looks at everybody.</p>
 */
public final class ChunkAudience {

    public static final Switch SWITCH = Switch.of("audience", true);
    static final int CROWD = Integer.getInteger("weft.audience.players", 8);

    private static final VarHandle STAMP;

    static {
        try {
            STAMP = MethodHandles.lookup().findVarHandle(Range.class, "stamp", int.class);
        } catch (final ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final NearbyPlayers.TrackedChunk chunk;
    private final ViewTracker view;
    private final int chunkX;
    private final int chunkZ;
    private final int layout;
    private long logged; // how much of the log is in here
    /** The chunk was sent to the player, and he is in its list of players in view distance. */
    private final long[] near;
    private Range[] ranges = new Range[3];
    private int size;
    /** Nobody reports changes to this object any more. */
    private boolean dropped;
    /** Somebody has come who is not one of the players of {@link #view}, or was not when he came. Written by the thread that runs his area. */
    private volatile boolean look;
    /** Of the view, when a player of another area was found here; or 0. */
    private int foreignAt;

    /** Who is in range of the chunk, among those to whom it was sent. */
    public static final class Range {

        final ChunkAudience owner;
        final int blocks;
        private final double squared;
        /**
         * Two bit sets, a word of each in turn: the players who see everything in the chunk, and those for whom it depends on
         * where the entity is.
         */
        private final long[] bits;
        boolean anyEdge;
        /** Counts the changes of the two sets. */
        int changes;
        /** {@link ViewTracker#stamp} when everything here was right, or 0. Who finds the current one here may read the rest. */
        private volatile int stamp;
        /** The last audience that was made for an entity. */
        Audience audience;

        private Range(final ChunkAudience owner, final int blocks, final int words) {
            this.owner = owner;
            this.blocks = blocks;
            this.squared = (double) blocks * blocks;
            this.bits = new long[words * 2];
        }

        /** See {@link IdleScan#prepare}. */
        int touch() {
            return (int) STAMP.getOpaque(this) + (int) this.bits[0];
        }

        boolean isCurrent(final int stamp) {
            return (int) STAMP.getAcquire(this) == stamp;
        }

        /** Brings this object up to date. False if it is outdated for good. */
        boolean refresh() {
            if (!this.owner.view.shared) {
                return this.refreshNow();
            }
            synchronized (this.owner.chunk) {
                return this.isCurrent(this.owner.view.stamp) || this.refreshNow();
            }
        }

        private boolean refreshNow() {
            if (this.owner.dropped || !this.owner.update()) {
                return false;
            }
            STAMP.setRelease(this, this.owner.view.stamp);
            return true;
        }

        /** The numbers from one word of a bit set who are in range of this place in the chunk. */
        long inRange(final int word, final double x, final double z, final ViewTracker view) {
            return this.bits[word * 2] | this.inRange(word, this.bits[word * 2 + 1], x, z, view);
        }

        /**
         * Whether the last step of the players has changed nothing for an entity that has not moved. Also right if it is hidden
         * from some of them: who saw it and is still in range sees it, and who did not see it and is out of range does not.
         *
         * @param viewers who sees the entity
         */
        boolean isSame(final long[] viewers, final double x, final double z, final ViewTracker view) {
            for (int word = 0; word < viewers.length; ++word) {
                final long moved = this.bits[word * 2 + 1] & view.moved[word];
                if (moved != 0L && this.inRange(word, moved, x, z, view) != (viewers[word] & moved)) {
                    return false;
                }
            }
            return true;
        }

        private long inRange(final int word, final long numbers, final double x, final double z, final ViewTracker view) {
            final double[] playerX = view.x;
            final double[] playerZ = view.z;
            final double[] sendSquared = view.sendSquared;
            long found = 0L;
            for (long left = numbers; left != 0L; left &= left - 1L) {
                final int bit = Long.numberOfTrailingZeros(left);
                final int number = (word << 6) + bit;
                final double dx = playerX[number] - x;
                final double dz = playerZ[number] - z;
                // dx * dx + dz * dz <= limit * limit, without a branch that the processor would have to guess
                final double inside = Math.min(this.squared, sendSquared[number]) - (dx * dx + dz * dz);
                found |= (Double.doubleToRawLongBits(inside) >>> 63 ^ 1L) << bit;
            }
            return found;
        }

        private void put(final int number, final boolean near) {
            final ChunkAudience owner = this.owner;
            final int word = (number >> 6) * 2;
            final long bit = 1L << number;
            long sure = 0L;
            long edge = 0L;
            if (near) {
                final int blocks = Math.min(this.blocks, owner.view.sendBlocks[number]);
                // whole numbers up to 2^26, so that the squares are exact in Paper's calculation as well
                final long x = (long) owner.view.cellX[number] << ViewTracker.CELL_SHIFT;
                final long z = (long) owner.view.cellZ[number] << ViewTracker.CELL_SHIFT;
                final long minX = (long) owner.chunkX << 4;
                final long minZ = (long) owner.chunkZ << 4;
                final long farX = Math.max(minX + 16 - x, x + ViewTracker.CELL - minX);
                final long farZ = Math.max(minZ + 16 - z, z + ViewTracker.CELL - minZ);
                final long gapX = Math.max(0L, Math.max(minX - x - ViewTracker.CELL, x - minX - 16));
                final long gapZ = Math.max(0L, Math.max(minZ - z - ViewTracker.CELL, z - minZ - 16));
                final long limit = (long) blocks * blocks;
                if (Math.max(farX, farZ) < 1 << 20 && farX * farX + farZ * farZ <= limit) {
                    sure = bit;
                } else if (Math.max(gapX, gapZ) < 1 << 20 && gapX * gapX + gapZ * gapZ <= limit) {
                    edge = bit;
                }
            }
            if ((this.bits[word] & bit) != sure || (this.bits[word + 1] & bit) != edge) {
                this.bits[word] = this.bits[word] & ~bit | sure;
                this.bits[word + 1] = this.bits[word + 1] & ~bit | edge;
                this.changed();
            }
        }

        private void changed() {
            long any = 0L;
            for (int i = 1; i < this.bits.length; i += 2) {
                any |= this.bits[i];
            }
            this.anyEdge = any != 0L;
            ++this.changes;
            STAMP.setRelease(this, 0);
        }
    }

    private ChunkAudience(final NearbyPlayers.TrackedChunk chunk, final ViewTracker view) {
        this.chunk = chunk;
        this.view = view;
        this.chunkX = chunk.weft$chunkX();
        this.chunkZ = chunk.weft$chunkZ();
        this.layout = view.layout;
        this.near = new long[view.words];
        this.fill();
    }

    /** The players for one range of this chunk, up to date. Null if there are not enough players near. */
    @Nullable
    static Range of(final NearbyPlayers.TrackedChunk chunk, final int players, final int blocks, final ViewTracker view) {
        if (view.shared) {
            synchronized (chunk) {
                final ChunkAudience audience = of(chunk, players, view);
                return audience == null ? null : audience.range(blocks);
            }
        }
        final ChunkAudience audience = of(chunk, players, view);
        return audience == null ? null : audience.range(blocks);
    }

    @Nullable
    private static ChunkAudience of(final NearbyPlayers.TrackedChunk chunk, final int players, final ViewTracker view) {
        ChunkAudience audience = chunk.weft$audience;
        if (players < (audience == null ? CROWD : CROWD / 2) || !view.hasPlaces) {
            if (audience != null) {
                audience.drop();
            }
            return null;
        }
        if (audience != null && audience.view == view && audience.foreignAt != 0 && audience.foreignAt == view.stamp) {
            return null;
        }
        if (audience == null || audience.view != view || audience.foreignAt != 0 || !audience.update()) {
            if (audience != null) {
                audience.drop();
            }
            chunk.weft$audience = audience = new ChunkAudience(chunk, view);
        }
        return audience.foreignAt == 0 ? audience : null;
    }

    int touch() {
        return (int) this.logged + (int) this.near[0];
    }

    private void drop() {
        this.dropped = true;
        if (this.chunk.weft$audience == this) {
            this.chunk.weft$audience = null;
        }
        for (int i = 0; i < this.size; ++i) {
            STAMP.setRelease(this.ranges[i], 0);
        }
    }

    /** The up to date players for one range. */
    private Range range(final int blocks) {
        final Range range = this.find(blocks);
        if (!range.isCurrent(this.view.stamp)) {
            range.refreshNow();
        }
        return range;
    }

    private Range find(final int blocks) {
        for (int i = 0; i < this.size; ++i) {
            if (this.ranges[i].blocks == blocks) {
                return this.ranges[i];
            }
        }
        if (this.size == this.ranges.length) {
            this.ranges = Arrays.copyOf(this.ranges, this.size * 2);
        }
        final Range range = new Range(this, blocks, this.near.length);
        this.fill(range);
        return this.ranges[this.size++] = range;
    }

    /** Looks at everybody. */
    private void fill() {
        this.logged = this.view.logged;
        Arrays.fill(this.near, 0L);
        this.look = false; // first: whoever comes now is in the list, or is reported after this
        final ReferenceList<ServerPlayer> players = this.chunk.getPlayers(NearbyPlayers.NearbyMapType.VIEW_DISTANCE);
        for (int i = 0, size = players == null ? 0 : players.size(); i < size; ++i) {
            final ServerPlayer player = players.getUnchecked(i);
            if (!this.view.isOwn(player)) {
                this.look = true;
                if (this.view.isForeign(player)) {
                    this.foreignAt = this.view.stamp;
                }
                continue;
            }
            final int number = this.view.numbers.number(player);
            if (number >> 6 < this.near.length && number >= 0 && this.isSent(player)) {
                this.near[number >> 6] |= 1L << number;
            }
        }
        for (int i = 0; i < this.size; ++i) {
            this.fill(this.ranges[i]);
        }
    }

    private void fill(final Range range) {
        Arrays.fill(range.bits, 0L);
        for (int word = 0; word < this.near.length; ++word) {
            for (long left = this.near[word]; left != 0L; left &= left - 1L) {
                range.put((word << 6) + Long.numberOfTrailingZeros(left), true);
            }
        }
        range.changed();
    }

    /** Whether a player of another area is in the list now. Those who belong to nobody yet have to be looked for again. */
    private boolean hasForeign() {
        this.look = false;
        final ReferenceList<ServerPlayer> players = this.chunk.getPlayers(NearbyPlayers.NearbyMapType.VIEW_DISTANCE);
        for (int i = 0, size = players == null ? 0 : players.size(); i < size; ++i) {
            final ServerPlayer player = players.getUnchecked(i);
            if (!this.view.isOwn(player)) {
                this.look = true;
                if (this.view.isForeign(player)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** What players have done since the last time. False if this object is outdated. */
    boolean update() {
        final ViewTracker view = this.view;
        if (this.layout != view.layout || this.foreignAt != 0 || this.look && this.hasForeign()) {
            return false;
        }
        final long logged = view.logged;
        if (this.logged != logged) {
            if (logged - this.logged > 512) {
                this.fill();
                return true;
            }
            for (long i = this.logged; i < logged; ++i) {
                int number = view.logged(i);
                if (number < 0) {
                    number = ~number;
                    final ServerPlayer player = view.numbers.player(number);
                    final boolean listed = player != null && this.isListed(player);
                    if (listed && view.isForeign(player)) { // he is in another area now
                        return false;
                    }
                    this.setNear(number, listed && view.isOwn(player) && this.isSent(player));
                    this.put(number);
                } else if ((this.near[number >> 6] & 1L << number) != 0L) {
                    this.put(number);
                }
            }
            this.logged = logged;
        }
        return true;
    }

    /**
     * The chunk was sent to the player or unloaded for him, or he came into its list or left it.
     *
     * @param listed whether he is in the list now
     */
    public void changed(final ServerPlayer player, final boolean listed) {
        if (!this.view.isOwn(player)) {
            if (listed) {
                this.look = true; // if he is new, the view tells about him when it sees him
            }
            return;
        }
        final int number = this.view.numbers.number(player);
        if (number >= 0 && this.layout == this.view.layout) {
            final boolean near = listed && this.isSent(player);
            // Every chunk is reported twice, for the list and for being sent. His place is not news, that is in the log.
            if (near != ((this.near[number >> 6] & 1L << number) != 0L)) {
                this.setNear(number, near);
                this.put(number);
            }
        }
    }

    public void changed(final ServerPlayer player) {
        this.changed(player, this.isListed(player));
    }

    private void setNear(final int number, final boolean near) {
        final long bit = 1L << number;
        this.near[number >> 6] = near ? this.near[number >> 6] | bit : this.near[number >> 6] & ~bit;
    }

    private void put(final int number) {
        final boolean near = (this.near[number >> 6] & 1L << number) != 0L;
        for (int i = 0; i < this.size; ++i) {
            this.ranges[i].put(number, near);
        }
    }

    private boolean isListed(final ServerPlayer player) {
        final ReferenceList<ServerPlayer> players = this.chunk.getPlayers(NearbyPlayers.NearbyMapType.VIEW_DISTANCE);
        return players != null && players.contains(player);
    }

    private boolean isSent(final ServerPlayer player) {
        return player.serverLevel().moonrise$getPlayerChunkLoader().isChunkSent(player, this.chunkX, this.chunkZ);
    }
}
