package weft.net;

import ca.spottedleaf.moonrise.common.PlatformHooks;
import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.common.misc.NearbyPlayers;
import com.google.common.collect.ImmutableList;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.jspecify.annotations.Nullable;
import weft.MainEpoch;
import weft.entity.ClassInfo;

/**
 * The part of a {@link ChunkMap.TrackedEntity} that remembers how safe its viewers are: the margin is the smallest
 * distance by which any player nearby misses being on the other side of the tracking range. As long as the players and
 * the entity together have moved less than that, and nothing else changed, every player gets the same answer, and
 * {@code updatePlayer} does nothing for a player whose answer stays the same. A superclass, so that the fields lie next
 * to the ones the tracker reads anyway.
 */
public abstract class TrackedViewers {

    /** Every entity is looked at again after this many ticks, against changes made behind the server's back. */
    static final int CHECK_EVERY = 128;
    static final ImmutableList<Entity> NO_PASSENGERS = ImmutableList.of(); // there is only one empty list

    /** Whether there ever was a tracker that is not {@link #weft$plain}. */
    private static boolean weft$foreign;

    private final boolean weft$plain;
    private final int weft$id;
    private boolean weft$visible;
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
        this.weft$uuid = entity.getUUID();
        this.weft$x = x;
        this.weft$z = z;
        this.weft$away = 0.0;
        this.weft$moves = entity.weft$moves;
        this.weft$margin = margin;
        this.weft$travel = view.travel;
    }
}
