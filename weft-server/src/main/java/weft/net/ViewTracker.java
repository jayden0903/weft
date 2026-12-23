package weft.net;

import ca.spottedleaf.moonrise.common.PlatformHooks;
import ca.spottedleaf.moonrise.common.misc.NearbyPlayers;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import weft.MainEpoch;
import weft.Switch;

/**
 * Knows what has changed for the players of one level since the entity tracker last looked at an entity, so that
 * {@link TrackedViewers} can prove that looking again would give the same viewers.
 *
 * <p>Whether a player sees an entity is a distance check and a few conditions. For the distance, {@link #travel} grows
 * every tick by the distance of the player who moved farthest: nobody can have come closer to an entity, or gone farther
 * away, by more than its growth plus the entity's own movement. Everything else about a player that the check reads is
 * compared here once per tick, and any change of it raises {@link #epoch}, which makes the tracker look at every entity
 * of the level again.</p>
 */
public final class ViewTracker {

    public static final Switch SWITCH = Switch.of("trackskip", true);

    /** The levels and the areas count together: an entity that gets into another area never finds the number of its last tracker there. */
    private static final AtomicLong LAST = new AtomicLong();

    /** Never 0. */
    long epoch = LAST.incrementAndGet();
    double travel;
    /** False if the level also limits the tracking range by height, which nothing here covers. */
    boolean usable = true;
    boolean anyHidden;
    int scan;
    int tick;

    private ServerLevel level;
    @Nullable
    private List<ServerPlayer> own;
    private int mainEpoch;
    private boolean foreignCode;
    private int rangeScale;

    /** Once per tick, before the tracker looks at the first entity of the level. */
    public void begin(final ServerLevel level) {
        this.begin(level, null);
    }

    /**
     * The same for an area. It only looks after its own players: {@link TrackedViewers} remembers nothing where others are near.
     *
     * @param own its players, null for all of the level
     */
    public void begin(final ServerLevel level, @Nullable final List<ServerPlayer> own) {
        this.level = level;
        this.own = own;
        ++this.tick;
        this.scan();
    }

    /** Code of a plugin may have run that is not an event listener ({@link MainEpoch} notices those). */
    public void foreignCode() {
        this.foreignCode = true;
    }

    /** Listeners run within the tracker's work and may move players: notice it before the next entity, as Paper does. */
    void refresh() {
        if (this.mainEpoch != MainEpoch.now() || this.foreignCode) {
            this.scan();
        }
    }

    private void scan() {
        this.mainEpoch = MainEpoch.now();
        this.foreignCode = false;
        ++this.scan;
        this.anyHidden = false;
        final boolean usable = !this.level.paperConfig().entities.trackingRangeY.enabled;
        boolean changed = usable != this.usable;
        this.usable = usable;
        double farthest = 0.0;

        // All players that can be in the lists of the tracker. Unlike level.players(), nobody else changes this one.
        final NearbyPlayers nearby = this.level.moonrise$getNearbyPlayers();
        for (final ServerPlayer player : this.own != null ? this.own : nearby.weft$players()) {
            final ViewerState state = player.weft$viewerState;
            state.scan = this.scan;
            final Object chunkLoader = player.moonrise$getChunkLoader();
            final boolean spectator = player.isSpectator();
            final Entity camera = player.getCamera();
            if (chunkLoader == null) {
                // A plugin's fake player. No chunk counts as sent to it, so it sees nothing, wherever it is. But others see it.
                changed |= state.owner != this || state.chunkLoader != null || state.spectator != spectator || state.camera != camera;
                state.owner = this;
                state.chunkLoader = null;
                state.spectator = spectator;
                state.camera = camera;
                continue;
            }

            final CraftPlayer bukkit = player.getBukkitEntity();
            final int sendDistance = PlatformHooks.get().getSendViewDistance(player);
            final double x = player.getX();
            final double z = player.getZ();
            final double dx = x - state.x;
            final double dz = z - state.z;
            final double moved = dx * dx + dz * dz;
            if (state.owner != this || state.chunkLoader != chunkLoader || state.sendDistance != sendDistance
                || state.spectator != spectator || state.camera != camera || state.connection != player.connection
                || state.hiddenVersion != bukkit.weft$hiddenVersion
                || bukkit.getClass() != CraftPlayer.class // may have its own canSee
                || !(moved < 1.0e12)) { // also NaN
                changed = true;
                state.owner = this;
                state.chunkLoader = chunkLoader;
                state.sendDistance = sendDistance;
                state.spectator = spectator;
                state.camera = camera;
                state.connection = player.connection;
                state.hiddenVersion = bukkit.weft$hiddenVersion;
            } else if (moved > farthest) {
                farthest = moved;
            }
            state.x = x;
            state.z = z;
            this.anyHidden |= bukkit.weft$hasHidden();
        }

        this.travel += Math.sqrt(farthest);
        if (this.travel > 1.0e6) { // keep it precise
            this.travel = 0.0;
            changed = true;
        }
        final int rangeScale = this.level.getServer().getScaledTrackingDistance(1 << 16);
        if (rangeScale != this.rangeScale) {
            this.rangeScale = rangeScale;
            changed = true;
        }
        if (changed) {
            this.epoch = LAST.incrementAndGet();
        }
    }
}
