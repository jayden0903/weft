package weft.net;

import ca.spottedleaf.moonrise.common.PlatformHooks;
import ca.spottedleaf.moonrise.common.misc.NearbyPlayers;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.util.Mth;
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
 *
 * <p>Where many players are near, that is too coarse: somebody is always just at the border. There, {@link ChunkAudience}
 * keeps the answer per chunk. For that every player of the level has a number and a place in the arrays below, and
 * {@link #log} says whose place has changed.</p>
 *
 * <p>Written by one thread, before the tracker starts or while no other thread looks at an entity. Any number of threads may
 * read it after that.</p>
 */
public final class ViewTracker {

    public static final Switch SWITCH = Switch.of("trackskip", true);

    /** Never 0. */
    long epoch = 1L;
    double travel;
    /** False if the level also limits the tracking range by height, which nothing here covers. */
    boolean usable = true;
    boolean anyHidden;
    int scan;
    int tick;

    // the players by number
    private static final int LOG = 1024; // a power of two
    /** A player whose cell has changed, or ~number if anything else has. Overwritten after {@value LOG} more entries. */
    private final int[] log = new int[LOG];
    /** The number of entries that were ever written. */
    long logged;
    /** Changes with every look at the players. Never 0. */
    int stamp = 1;
    /** Changes when nothing that is stored per chunk is right any more. */
    int layout = 1;
    /** Changes with everything about a player that is asked per entity: game mode, camera, hidden entities. */
    int conditions;
    /** Length of all bit sets. */
    int words = 1;
    private ServerPlayer[] players = new ServerPlayer[64];
    private ServerPlayerConnection[] connections = new ServerPlayerConnection[64];
    double[] x = new double[64];
    double[] z = new double[64];
    /** Whose place or view distance has changed with the last {@link #stamp}. */
    long[] moved = new long[1];
    /** The number of the player's cell of {@link #CELL} by {@link #CELL} blocks. */
    int[] cellX = new int[64];
    int[] cellZ = new int[64];
    /** The view distance in blocks. */
    int[] sendBlocks = new int[64];
    double[] sendSquared = new double[64];
    private long[] taken = new long[1];
    private final IntArrayList left = new IntArrayList();
    long[] spectators = new long[1];
    /** Players who may have hidden something, or whose {@code canSee} is not the server's: they have to be asked. */
    long[] asked = new long[1];
    boolean anySpectator;
    boolean anyAsked;
    // Whom these players have to be asked about. A plugin that hides a few players from everybody makes all of them such players.
    private final ObjectOpenHashSet<UUID> hidden = new ObjectOpenHashSet<>();
    private boolean anyOwnSee; // then about everybody
    private int hiddenAt = -1; // conditions

    private long[] different = new long[1];

    static final int CELL_SHIFT = Integer.getInteger("weft.audience.cell", 2);
    static final int CELL = 1 << CELL_SHIFT;

    private ServerLevel level;
    private int mainEpoch;
    private boolean foreignCode;
    private int rangeScale;

    /** Whether anything needs this. */
    public static boolean enabled() {
        return SWITCH.enabled() || ChunkAudience.SWITCH.enabled();
    }

    /** Once per tick, before the tracker looks at the first entity of the level. */
    public void begin(final ServerLevel level) {
        this.level = level;
        ++this.tick;
        for (int i = 0; i < this.left.size(); ++i) {
            final int number = this.left.getInt(i);
            this.taken[number >> 6] &= ~(1L << number);
        }
        this.left.clear();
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

    /** The player enters the level, before he is in any list of {@link NearbyPlayers}. */
    public void join(final ServerPlayer player) {
        final ViewerState state = player.weft$viewerState;
        if (state.numbering != null) { // does not happen, a player is in one level
            ++state.numbering.layout;
            state.numbering.leave(player);
        }
        int number = 0;
        while (number < this.players.length && (this.taken[number >> 6] & 1L << number) != 0L) {
            ++number;
        }
        if (number == this.players.length) {
            this.grow();
        }
        this.taken[number >> 6] |= 1L << number;
        this.players[number] = player;
        state.numbering = this;
        state.number = number;
        state.owner = null; // the next scan compares everything
        this.place(number, player.getX(), player.getZ());
        this.setSendDistance(number, PlatformHooks.get().getSendViewDistance(player));
        this.setConnection(number, player.connection);
        this.setConditions(number, player.isSpectator(), true);
    }

    /** The player has left the level and all lists of {@link NearbyPlayers}. */
    public void leave(final ServerPlayer player) {
        final ViewerState state = player.weft$viewerState;
        if (state.numbering != this) {
            return;
        }
        final int number = state.number;
        state.numbering = null;
        state.owner = null;
        this.players[number] = null;
        this.setConnection(number, null);
        this.setConditions(number, false, false);
        this.left.add(number); // nobody else gets it in this tick
    }

    private void grow() {
        final int size = this.players.length * 2;
        this.words = size >> 6;
        this.players = Arrays.copyOf(this.players, size);
        this.x = Arrays.copyOf(this.x, size);
        this.z = Arrays.copyOf(this.z, size);
        this.cellX = Arrays.copyOf(this.cellX, size);
        this.cellZ = Arrays.copyOf(this.cellZ, size);
        this.sendBlocks = Arrays.copyOf(this.sendBlocks, size);
        this.sendSquared = Arrays.copyOf(this.sendSquared, size);
        this.taken = Arrays.copyOf(this.taken, this.words);
        this.moved = Arrays.copyOf(this.moved, this.words);
        this.spectators = Arrays.copyOf(this.spectators, this.words);
        this.asked = Arrays.copyOf(this.asked, this.words);
        this.connections = Arrays.copyOf(this.connections, size);
        ++this.layout;
    }

    private void place(final int number, final double x, final double z) {
        this.x[number] = x;
        this.z[number] = z;
        this.cellX[number] = cell(x);
        this.cellZ[number] = cell(z);
    }

    private void setSendDistance(final int number, final int chunks) {
        this.sendBlocks[number] = chunks * 16;
        this.sendSquared[number] = (double) this.sendBlocks[number] * this.sendBlocks[number];
    }

    private static int cell(final double coordinate) {
        return coordinate == coordinate ? Mth.floor(coordinate) >> CELL_SHIFT : Integer.MIN_VALUE; // NaN is near to nothing
    }

    private void setConnection(final int number, @Nullable final ServerPlayerConnection connection) {
        if (this.connections[number] != connection) {
            final ServerPlayerConnection[] connections = this.connections.clone();
            connections[number] = connection;
            this.connections = connections;
        }
    }

    private void setConditions(final int number, final boolean spectator, final boolean asked) {
        final int word = number >> 6;
        final long bit = 1L << number;
        this.spectators[word] = spectator ? this.spectators[word] | bit : this.spectators[word] & ~bit;
        this.asked[word] = asked ? this.asked[word] | bit : this.asked[word] & ~bit;
        long anySpectator = 0L;
        long anyAsked = 0L;
        for (int i = 0; i < this.words; ++i) {
            anySpectator |= this.spectators[i];
            anyAsked |= this.asked[i];
        }
        this.anySpectator = anySpectator != 0L;
        this.anyAsked = anyAsked != 0L;
        ++this.conditions;
    }

    private void collectHidden() {
        this.hidden.clear();
        this.anyOwnSee = false;
        for (int word = 0; word < this.words; ++word) {
            for (long left = this.asked[word]; left != 0L; left &= left - 1L) {
                final CraftPlayer bukkit = this.players[(word << 6) + Long.numberOfTrailingZeros(left)].getBukkitEntity();
                this.anyOwnSee |= bukkit.getClass() != CraftPlayer.class;
                this.hidden.addAll(bukkit.weft$hidden());
            }
        }
        this.hiddenAt = this.conditions;
    }

    /** Whether one of the {@link #asked} players may have another answer for this entity than its visibility by default. */
    boolean isHidden(final Entity entity) {
        return this.anyOwnSee || this.hiddenAt != this.conditions || this.hidden.contains(entity.getUUID());
    }

    private void log(final int entry) {
        this.log[(int) this.logged++ & LOG - 1] = entry;
    }

    int logged(final long index) {
        return this.log[(int) index & LOG - 1];
    }

    /**
     * The connections by number. The array is never written again: a player who comes, goes or changes his connection makes a
     * new one. A number that became free goes to somebody else after the next start of the tracker at the earliest.
     */
    public ServerPlayerConnection[] connections() {
        return this.connections;
    }

    @Nullable
    ServerPlayer player(final int number) {
        return this.players[number];
    }

    /** The number of the player in this level, or -1. */
    public int number(final ServerPlayer player) {
        final ViewerState state = player.weft$viewerState;
        return state.numbering == this ? state.number : -1;
    }

    /** A bit set for the thread that writes this object. Others need their own. */
    public long[] different() {
        if (this.different.length != this.words) {
            this.different = new long[this.words];
        }
        return this.different;
    }

    public static boolean any(final long[] bits) {
        for (final long word : bits) {
            if (word != 0L) {
                return true;
            }
        }
        return false;
    }

    /** Whether the number of the player is in the set. */
    public boolean contains(final long[] bits, final ServerPlayer player) {
        final ViewerState state = player.weft$viewerState;
        return state.numbering == this && state.number >> 6 < bits.length && (bits[state.number >> 6] & 1L << state.number) != 0L;
    }

    /** These players as an audience, or null if one of them has no number here or not the connection that belongs to it. */
    @Nullable
    public Audience audience(final List<ServerPlayer> players) {
        final long[] bits = new long[this.words];
        for (int i = 0, size = players.size(); i < size; ++i) {
            final ServerPlayer player = players.get(i);
            final int number = this.number(player);
            if (number < 0 || player.connection == null || this.connections[number] != player.connection) {
                return null;
            }
            bits[number >> 6] |= 1L << number;
        }
        return Audience.of(bits);
    }

    /** Writes the numbers of these connections into the empty bit set. False if one of them has none. */
    boolean numbers(final Iterable<ServerPlayerConnection> viewers, final long[] bits) {
        for (final ServerPlayerConnection viewer : viewers) {
            final ServerPlayer player = viewer.getPlayer();
            final int number = player == null ? -1 : this.number(player);
            if (number < 0 || this.connections[number] != viewer) {
                return false;
            }
            bits[number >> 6] |= 1L << number;
        }
        return true;
    }

    private void scan() {
        this.mainEpoch = MainEpoch.now();
        this.foreignCode = false;
        ++this.scan;
        if (++this.stamp == 0) {
            this.stamp = 1;
        }
        Arrays.fill(this.moved, 0L);
        this.anyHidden = false;
        final boolean usable = !this.level.paperConfig().entities.trackingRangeY.enabled;
        boolean changed = usable != this.usable;
        if (changed) { // the configuration was loaded again
            ++this.layout;
        }
        this.usable = usable;
        double farthest = 0.0;

        // All players that can be in the lists of the tracker. Unlike level.players(), nobody else changes this one.
        final NearbyPlayers nearby = this.level.moonrise$getNearbyPlayers();
        for (final ServerPlayer player : nearby.weft$players()) {
            final ViewerState state = player.weft$viewerState;
            state.scan = this.scan;
            final Object chunkLoader = player.moonrise$getChunkLoader();
            final boolean spectator = player.isSpectator();
            final Entity camera = player.getCamera();
            final int number = state.numbering == this ? state.number : -1;
            if (chunkLoader == null) {
                // A plugin's fake player. No chunk counts as sent to it, so it sees nothing, wherever it is. But others see it.
                if (state.owner != this || state.chunkLoader != null || state.spectator != spectator || state.camera != camera) {
                    changed = true;
                    if (number >= 0) {
                        this.setConditions(number, spectator, false);
                        this.log(~number);
                    }
                }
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
            final boolean ownSee = bukkit.getClass() != CraftPlayer.class; // may have its own canSee
            if (state.owner != this || state.chunkLoader != chunkLoader || state.sendDistance != sendDistance
                || state.spectator != spectator || state.camera != camera || state.connection != player.connection
                || state.hiddenVersion != bukkit.weft$hiddenVersion
                || ownSee
                || !(moved < 1.0e12)) { // also NaN
                changed = true;
                if (number >= 0) {
                    if (state.owner != this || state.chunkLoader == null || state.spectator != spectator || state.camera != camera
                        || state.hiddenVersion != bukkit.weft$hiddenVersion || ownSee) {
                        this.setConditions(number, spectator, ownSee || bukkit.weft$hasHidden());
                    }
                    if (this.connections[number] != player.connection) {
                        this.setConnection(number, player.connection);
                        ++this.layout;
                    }
                    if (state.owner != this || state.chunkLoader != chunkLoader || state.sendDistance != sendDistance || !(moved < 1.0e12)) {
                        this.place(number, x, z);
                        this.setSendDistance(number, sendDistance);
                        this.moved[number >> 6] |= 1L << number;
                        this.log(~number);
                    }
                }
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
            if (moved != 0.0) {
                state.x = x;
                state.z = z;
                if (number >= 0) {
                    this.x[number] = x;
                    this.z[number] = z;
                    this.moved[number >> 6] |= 1L << number;
                    final int cellX = cell(x);
                    final int cellZ = cell(z);
                    if (cellX != this.cellX[number] || cellZ != this.cellZ[number]) {
                        this.cellX[number] = cellX;
                        this.cellZ[number] = cellZ;
                        this.log(number);
                    }
                }
            }
            this.anyHidden |= bukkit.weft$hasHidden();
        }

        if (this.hiddenAt != this.conditions) {
            this.collectHidden();
        }

        this.travel += Math.sqrt(farthest);
        if (this.travel > 1.0e6) { // keep it precise
            this.travel = 0.0;
            changed = true;
        }
        final int rangeScale = this.level.getServer().getScaledTrackingDistance(1 << 16);
        if (rangeScale != this.rangeScale) {
            this.rangeScale = rangeScale;
            ++this.layout;
            changed = true;
        }
        if (changed) {
            ++this.epoch;
        }
    }
}
