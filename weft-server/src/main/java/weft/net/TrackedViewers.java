package weft.net;

import ca.spottedleaf.moonrise.common.PlatformHooks;
import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.common.misc.NearbyPlayers;
import com.google.common.collect.ImmutableList;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.jspecify.annotations.Nullable;
import weft.MainEpoch;
import weft.Switch;
import weft.entity.ClassInfo;
import weft.Verify;
import weft.Weft;

/**
 * The part of a {@link ChunkMap.TrackedEntity} that remembers how safe its viewers are: the margin is the smallest
 * distance by which any player nearby misses being on the other side of the tracking range. As long as the players and
 * the entity together have moved less than that, and nothing else changed, every player gets the same answer, and
 * {@code updatePlayer} does nothing for a player whose answer stays the same. A superclass, so that the fields lie next
 * to the ones the tracker reads anyway.
 *
 * <p>Where many players are near, the viewers are compared with the {@link ChunkAudience} instead. Then either
 * {@link #weft$range} is set or {@link #weft$epoch}, never both.</p>
 */
public abstract class TrackedViewers {

    /** Asks only the players whose answer has changed, by number, instead of looking for them in two lists. */
    public static final Switch BITS = Switch.of("tracker.bits", true);

    /** Every entity is looked at again after this many ticks, against changes made behind the server's back. */
    static final int CHECK_EVERY = 128;
    static final ImmutableList<Entity> NO_PASSENGERS = ImmutableList.of(); // there is only one empty list

    /** Whether there ever was a tracker that is not {@link #weft$plain}. */
    private static boolean weft$foreign;

    private final boolean weft$plain;
    private final int weft$id;
    private boolean weft$visible; // by default, when weft$epoch was set or the viewers were compared
    boolean weft$seen; // by any player, when weft$epoch was set
    int weft$version; // of the chunk
    private int weft$moves; // of the entity, when weft$away was right
    long weft$epoch; // 0: nothing remembered
    private double weft$x;
    private double weft$z;
    private double weft$away; // how far the entity is from there
    private double weft$margin;
    private double weft$travel;
    private UUID weft$uuid;
    Set<ServerPlayerConnection> weft$viewers; // the set that reports changes
    boolean weft$nobody; // see weft$nobodyNear
    NearbyPlayers.TrackedChunk weft$emptyChunk;

    ChunkAudience.@Nullable Range weft$range; // the one that the viewers were compared with
    private int weft$changes; // of the range, when that gave these viewers
    private int weft$conditions; // of the ViewTracker, at the same time
    private int weft$stamp; // of the ViewTracker, when the viewers were compared for weft$x and weft$z for the last time; or 0
    private long @Nullable [] weft$bits; // the viewers by number, if weft$counted
    private boolean weft$counted;
    private int weft$layout; // of the ViewTracker, for the bits and the audience
    private @Nullable Audience weft$audience;
    private boolean weft$hidden; // see weft$isHidden
    private int weft$hiddenAt = -1; // conditions of the ViewTracker for that

    protected TrackedViewers(final Entity entity) {
        // broadcastToPlayer: the two implementations in the server read only what ViewTracker compares
        this.weft$plain = this.getClass() == ChunkMap.TrackedEntity.class && entity.weft$classInfo.serverClass();
        this.weft$id = entity.getId();
        weft$foreign |= !this.weft$plain;
    }

    /** Whether some tracker may run code of a plugin. Plugins put their own trackers into ChunkMap.entityMap themselves. */
    public static boolean weft$anyForeign() {
        return weft$foreign;
    }

    /** Whether both the tracker and its entity are of a class of the server. */
    public final boolean weft$isPlain() {
        return this.weft$plain;
    }

    /** The tracker starts with this entity. */
    public final void weft$begin(final ViewTracker view) {
        if (this.weft$plain) {
            TrackerBatch.collect();
        } else { // runs code of a plugin, which may write to the players' channels or move them
            TrackerBatch.interrupt();
            view.foreignCode();
        }
    }

    /**
     * Whether the viewers would come out the same as last time.
     *
     * @param chunk the same one as last time
     */
    protected final boolean weft$unchanged(
        final Entity entity, final Set<ServerPlayerConnection> seenBy, final NearbyPlayers.TrackedChunk chunk, final ViewTracker view
    ) {
        // The first test comes before the refresh: that looks at all players, for nothing if this entity is evaluated anyway.
        if (this.weft$epoch == 0L || seenBy != this.weft$viewers) { // a plugin may have put its own set there
            return false;
        }
        view.refresh();
        if (this.weft$epoch != view.epoch || this.weft$isCheck(view)) {
            return false;
        }
        if (entity instanceof final ServerPlayer player && (player.weft$viewerState.owner != view || player.weft$viewerState.scan != view.scan)) {
            return false; // nobody compared this player's game mode and camera
        }
        return this.weft$sameViewers(entity, chunk, view);
    }

    /** Whether it is time for the regular look at this entity. */
    final boolean weft$isCheck(final ViewTracker view) {
        return ((this.weft$id + view.tick) & (CHECK_EVERY - 1)) == 0;
    }

    /** The part of {@link #weft$unchanged} that depends on the entity and its chunk. */
    final boolean weft$sameViewers(final Entity entity, final NearbyPlayers.TrackedChunk chunk, final ViewTracker view) {
        // The range of an entity depends on its passengers.
        if (entity.passengers != NO_PASSENGERS || entity.visibleByDefault != this.weft$visible || this.weft$version != chunk.weft$version) {
            return false;
        }
        if (view.anyHidden && entity.getUUID() != this.weft$uuid) {
            return false;
        }
        if (entity.weft$moves != this.weft$moves) { // most have not moved, and then their position is one object less to read
            final double x = entity.getX();
            final double z = entity.getZ();
            if (!chunk.weft$contains(x, z)) {
                return false;
            }
            final double dx = x - this.weft$x;
            final double dz = z - this.weft$z;
            this.weft$away = Math.sqrt(dx * dx + dz * dz);
            this.weft$moves = entity.weft$moves;
        }
        return this.weft$margin - (view.travel - this.weft$travel) > this.weft$away;
    }

    /** The viewers were changed, or looked at while the switch is off. */
    protected final void weft$forget() {
        this.weft$epoch = 0L;
        this.weft$nobody = false;
        this.weft$range = null;
        this.weft$counted = false;
        this.weft$audience = null;
    }

    /** Whether something is remembered that can prove that the viewers are the same. */
    final boolean weft$knows() {
        return this.weft$epoch != 0L || this.weft$range != null;
    }

    /**
     * {@link #weft$unchanged} where many players are near.
     *
     * @param chunk     the same one as last time
     * @param different a bit set to work with
     */
    protected final boolean weft$unchangedAudience(
        final Entity entity, final Set<ServerPlayerConnection> seenBy, final NearbyPlayers.TrackedChunk chunk, final ViewTracker view, final long[] different
    ) {
        if (this.weft$range == null || seenBy != this.weft$viewers) {
            return false;
        }
        view.refresh();
        return !this.weft$isCheck(view) && this.weft$sameAudience(entity, chunk, view, different);
    }

    /** The part of it that depends on the entity and its chunk. */
    final boolean weft$sameAudience(final Entity entity, final NearbyPlayers.TrackedChunk chunk, final ViewTracker view, final long[] different) {
        final ChunkAudience.Range range = this.weft$range;
        if (entity.passengers != NO_PASSENGERS || this.weft$layout != view.layout || !range.isCurrent(view.stamp) && !range.refresh()) {
            return false;
        }
        if (entity.weft$moves != this.weft$moves && !this.weft$place(entity, chunk)) {
            return false;
        }
        if (range.changes == this.weft$changes && view.conditions == this.weft$conditions
            && (!range.anyEdge || this.weft$stamp == view.stamp
                || this.weft$stamp != 0 && this.weft$stamp == view.stamp - 1 && range.isSame(this.weft$bits, this.weft$x, this.weft$z, view))
            // Whether it is hidden from somebody does not matter: that is the same as last time.
            && entity.visibleByDefault == this.weft$visible && (!view.anyAsked || entity.getUUID() == this.weft$uuid)
            && (!(entity instanceof final ServerPlayer player) || player.weft$viewerState.owner == view && player.weft$viewerState.scan == view.scan)) {
            this.weft$stamp = view.stamp;
            return true;
        }
        if (this.weft$compare(entity, range, view, different)) {
            return false;
        }
        this.weft$changes = range.changes;
        this.weft$conditions = view.conditions;
        this.weft$stamp = view.stamp;
        return true;
    }

    /** Remembers where the entity is. False if that is not in the chunk. */
    private boolean weft$place(final Entity entity, final NearbyPlayers.TrackedChunk chunk) {
        final double x = entity.getX();
        final double z = entity.getZ();
        if (!chunk.weft$contains(x, z)) {
            return false;
        }
        if (entity.weft$moves != this.weft$moves || x != this.weft$x || z != this.weft$z) {
            this.weft$x = x;
            this.weft$z = z;
            this.weft$moves = entity.weft$moves;
            this.weft$stamp = 0; // also for those who have not moved
        }
        return true;
    }

    /**
     * Finds the players whose answer has changed.
     *
     * @param different their numbers, afterwards
     * @return null if Paper's loop has to look at everybody
     */
    protected final ChunkAudience.@Nullable Range weft$look(
        final Entity entity, final Set<ServerPlayerConnection> seenBy, final NearbyPlayers.TrackedChunk chunk, final int players,
        final int blocks, final ViewTracker view, final long[] different
    ) {
        if (!this.weft$plain || !SeenBySet.reportsTo(this, seenBy)) { // a plugin has put its own set there
            return null;
        }
        view.refresh();
        if (!view.usable) {
            return null;
        }
        final CraftEntity bukkit = entity.getBukkitEntityRaw();
        if (bukkit != null && !ClassInfo.isVanilla(bukkit.getClass())) {
            return null; // may have its own answers for canSee
        }
        final ChunkAudience.Range range = ChunkAudience.of(chunk, players, blocks, view);
        if (range == null || !this.weft$place(entity, chunk) || !this.weft$count(seenBy, view)) {
            return null;
        }
        if (this.weft$isCheck(view)) {
            Arrays.fill(different, -1L);
        } else {
            this.weft$compare(entity, range, view, different);
        }
        return range;
    }

    /** Fills {@link #weft$bits} if they are not right. False if one of the viewers has no number, a plugin has put him there. */
    private boolean weft$count(final Set<ServerPlayerConnection> seenBy, final ViewTracker view) {
        if (this.weft$counted && this.weft$layout == view.layout) {
            return true;
        }
        if (this.weft$bits == null || this.weft$bits.length != view.words) {
            this.weft$bits = new long[view.words];
        } else {
            Arrays.fill(this.weft$bits, 0L);
        }
        this.weft$audience = null;
        this.weft$layout = view.layout;
        return this.weft$counted = view.numbers.numbers(seenBy, this.weft$bits);
    }

    /** See {@link IdleScan#prepare}. */
    final int weft$touchBits() {
        final long[] bits = this.weft$range == null ? null : this.weft$bits;
        return bits == null ? 0 : (int) bits[0];
    }

    /** {@link ViewTracker#isHidden}, asked once until somebody hides or shows something. */
    private boolean weft$isHidden(final Entity entity, final ViewTracker view) {
        if (!view.anyAsked) {
            return false;
        }
        if (this.weft$hiddenAt != view.conditions || entity.getUUID() != this.weft$uuid) {
            this.weft$uuid = entity.getUUID();
            this.weft$hidden = view.isHidden(entity);
            this.weft$hiddenAt = view.conditions;
        }
        return this.weft$hidden;
    }

    public abstract void updatePlayer(ServerPlayer player);

    public abstract void removePlayer(ServerPlayer player);

    /**
     * {@code updatePlayer} for those of these players who are in the list. Whoever sees the entity and has left the list is one of them: he is not near, so his answer has changed.
     *
     * @param different what {@link #weft$look} has found
     * @param purge     whether those who are not in the list stop seeing the entity
     * @param mainEpoch {@link MainEpoch#now} from before anybody was looked for
     * @return false if code of a plugin has run: then others may have changed too, and Paper's loops have to look at all from the start. It does no harm to ask somebody twice
     */
    protected final boolean weft$updateChanged(final ReferenceList<ServerPlayer> players, final PlayerNumbers numbers, final long[] different, final boolean purge, final int mainEpoch) {
        for (int word = 0; word < different.length; ++word) {
            for (long left = different[word]; left != 0L; left &= left - 1L) {
                final ServerPlayer player = numbers.player((word << 6) + Long.numberOfTrailingZeros(left));
                if (player == null) { // has just left, or the regular look at everybody
                    continue;
                }
                if (players.contains(player)) {
                    this.updatePlayer(player);
                } else if (purge) {
                    this.removePlayer(player);
                }
                if (MainEpoch.now() != mainEpoch) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Whether the viewers are not those who can see the entity now, by the rule of {@code updatePlayer}. */
    private boolean weft$compare(final Entity entity, final ChunkAudience.Range range, final ViewTracker view, final long[] different) {
        final double x = this.weft$x;
        final double z = this.weft$z;
        final int words = view.words;
        for (int word = 0; word < words; ++word) {
            different[word] = range.inRange(word, x, z, view);
        }
        if (entity instanceof final ServerPlayer player) {
            final int own = view.numbers.number(player);
            if (own >= 0 && own >> 6 < words) {
                different[own >> 6] &= ~(1L << own);
            }
            final boolean ownCamera = player.getCamera() == player;
            if (player.isSpectator()) {
                for (int word = 0; word < words; ++word) {
                    different[word] &= ownCamera ? view.spectators[word] : 0L;
                }
            } else if (!ownCamera && view.anySpectator) {
                for (int word = 0; word < words; ++word) {
                    different[word] &= ~view.spectators[word];
                }
            }
        }
        final boolean visible = entity.visibleByDefault;
        this.weft$visible = visible;
        final boolean hidden = this.weft$isHidden(entity, view); // also remembers the UUID
        if (!visible || hidden) {
            for (int word = 0; word < words; ++word) {
                final long asked = different[word] & view.asked[word];
                if (!visible) {
                    different[word] = asked; // the others have not been shown anything
                }
                for (long left = asked; left != 0L; left &= left - 1L) {
                    final ServerPlayer viewer = view.numbers.player((word << 6) + Long.numberOfTrailingZeros(left));
                    if (viewer == null || !viewer.getBukkitEntity().canSee(entity.getBukkitEntity())) {
                        different[word] &= ~(left & -left);
                    }
                }
            }
        }
        long any = 0L;
        for (int word = 0; word < words; ++word) {
            any |= different[word] ^= this.weft$bits[word];
        }
        return any != 0L;
    }

    /**
     * The changes have been made: remember what came out.
     *
     * @param foreign whether code of a plugin has run since {@link #weft$look}
     */
    protected final void weft$settle(
        final Entity entity, final Set<ServerPlayerConnection> seenBy, final ChunkAudience.Range range, final ViewTracker view, final long[] different,
        final boolean foreign
    ) {
        boolean known = !foreign && different[0] != -1L;
        long unexpected = 0L;
        if (known) {
            long any = 0L;
            int size = 0;
            final ServerPlayerConnection[] connections = view.numbers.connections();
            for (int word = 0; word < different.length; ++word) {
                any |= different[word];
                for (long left = different[word]; left != 0L; left &= left - 1L) {
                    final long bit = left & -left;
                    final boolean sees = seenBy.contains(connections[(word << 6) + Long.numberOfTrailingZeros(left)]);
                    unexpected |= sees == ((this.weft$bits[word] & bit) != 0L) ? 1L : 0L; // should be the other way round now
                    this.weft$bits[word] = sees ? this.weft$bits[word] | bit : this.weft$bits[word] & ~bit;
                }
                size += Long.bitCount(this.weft$bits[word]);
            }
            if (any != 0L) {
                this.weft$audience = null;
            }
            this.weft$counted = true; // changing the set has reset it
            known = size == seenBy.size(); // plugins that look at packets on this thread run without an event
        }
        if (!known) {
            this.weft$forget();
            if (!this.weft$count(seenBy, view)) {
                return;
            }
            unexpected = 1L;
        }
        this.weft$epoch = 0L;
        this.weft$nobody = false;
        this.weft$viewers = seenBy;
        this.weft$seen = !seenBy.isEmpty();
        // With passengers the range can be larger, and nobody tells when they are gone.
        this.weft$range = foreign || entity.passengers != NO_PASSENGERS ? null : range;
        this.weft$changes = unexpected == 0L ? range.changes : range.changes - 1;
        this.weft$conditions = view.conditions;
        this.weft$stamp = view.stamp;
    }

    /** The viewers as an audience, or null if one of them has no number: then every connection has to be asked on its own. */
    protected final @Nullable Audience weft$audience(final Set<ServerPlayerConnection> seenBy, final ViewTracker view) {
        if (!SeenBySet.reportsTo(this, seenBy)) { // a plugin has put its own set there, which does not tell when it changes
            return null;
        }
        if (this.weft$audience != null && this.weft$layout == view.layout) {
            if (Weft.VERIFY) {
                final Audience known = this.weft$audience;
                Verify.check("tape.audience", view.numbers.areAll(known, seenBy), () -> "kept " + known.size() + " viewers, there are " + seenBy.size());
            }
            return this.weft$audience;
        }
        if (!this.weft$count(seenBy, view)) {
            return null;
        }
        final ChunkAudience.Range range = this.weft$range;
        final Audience audience = Audience.of(this.weft$bits, range == null ? null : range.audience);
        if (range != null) {
            range.audience = audience;
        }
        return this.weft$audience = audience;
    }

    /**
     * The same without writing anything here, for a turn of a {@link weft.team.Team}: turns of others can send something about this entity at the same time. Nobody comes to see
     * it or stops while turns run.
     */
    protected final @Nullable Audience weft$audienceBeside(final Set<ServerPlayerConnection> seenBy, final ViewTracker view) {
        if (!SeenBySet.reportsTo(this, seenBy)) {
            return null;
        }
        final Audience audience = this.weft$audience;
        if (audience != null && this.weft$layout == view.layout) {
            return audience;
        }
        final long[] bits = new long[view.numbers.words()];
        return view.numbers.numbers(seenBy, bits) ? Audience.of(bits) : null;
    }

    /**
     * Sends one of the packets of an entity that moves, see {@link Tape#move}.
     *
     * @return false if the caller has to make a packet and send it
     */
    public boolean weft$move(final int kind, final int x, final int y, final int z, final byte yRot, final byte xRot, final boolean onGround) {
        return false;
    }

    /** The same for the packet with everything in it. */
    public boolean weft$sync(final Entity entity) {
        return false;
    }

    /**
     * No player is near, so nobody can see the entity until that changes.
     *
     * @param chunk null if the chunk of the entity has no players at all
     */
    protected final void weft$nobodyNear(final Set<ServerPlayerConnection> seenBy, final NearbyPlayers.@Nullable TrackedChunk chunk) {
        if (this.weft$plain && seenBy instanceof SeenBySet) {
            this.weft$viewers = seenBy;
            this.weft$epoch = 0L;
            this.weft$range = null;
            this.weft$nobody = true;
            this.weft$emptyChunk = chunk;
            if (chunk != null) {
                this.weft$version = chunk.weft$version;
            }
        }
    }

    /**
     * Called after every player was looked at.
     *
     * @param range     how far away the entity can be seen, without the players' own view distance
     * @param mainEpoch {@link MainEpoch#value} from before that
     */
    protected final void weft$remember(
        final Entity entity, final Set<ServerPlayerConnection> seenBy, final NearbyPlayers.TrackedChunk chunk,
        final ReferenceList<ServerPlayer> players, final int range, final ViewTracker view, final int mainEpoch
    ) {
        this.weft$epoch = 0L;
        this.weft$nobody = false;
        this.weft$range = null;
        // The epoch: a listener may have changed something after a player was looked at.
        if (!this.weft$plain || !view.usable || mainEpoch != MainEpoch.now() || entity.passengers != NO_PASSENGERS) {
            return;
        }
        if (!(seenBy instanceof SeenBySet)) {
            return; // a plugin has put its own set there
        }
        if (this.weft$viewers != seenBy) {
            this.weft$viewers = seenBy;
        }
        final CraftEntity bukkit = entity.getBukkitEntityRaw();
        if (bukkit != null && !ClassInfo.isVanilla(bukkit.getClass())) {
            return; // may have its own answers for canSee
        }
        final double x = entity.getX();
        final double z = entity.getZ();
        if (!chunk.weft$contains(x, z)) {
            return; // whether the chunk was sent was asked for another one
        }
        double margin = Double.POSITIVE_INFINITY;
        final ServerPlayer[] playersRaw = players.getRawDataUnchecked();
        for (int i = 0, len = players.size(); i < len; ++i) {
            final ServerPlayer player = playersRaw[i];
            if (player.weft$viewerState.owner != view) {
                return; // he belongs to another area, nobody would tell this one what he does
            }
            if (player == entity || player.moonrise$getChunkLoader() == null) {
                continue;
            }
            final double dx = player.getX() - x;
            final double dz = player.getZ() - z;
            final double limit = Math.min(range, PlatformHooks.get().getSendViewDistance(player) * 16);
            margin = Math.min(margin, Math.abs(Math.sqrt(dx * dx + dz * dz) - limit)); // NaN stays NaN
        }
        margin -= 1.0e-3; // rounding
        if (!(margin > 0.0)) {
            return;
        }
        this.weft$epoch = view.epoch;
        this.weft$seen = !seenBy.isEmpty();
        this.weft$version = chunk.weft$version;
        this.weft$visible = entity.visibleByDefault;
        if (this.weft$uuid != entity.getUUID()) {
            this.weft$uuid = entity.getUUID();
            this.weft$hiddenAt = -1;
        }
        this.weft$x = x;
        this.weft$z = z;
        this.weft$away = 0.0;
        this.weft$moves = entity.weft$moves;
        this.weft$margin = margin;
        this.weft$travel = view.travel;
    }
}
