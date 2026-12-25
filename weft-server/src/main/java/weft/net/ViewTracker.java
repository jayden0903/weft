package weft.net;

import ca.spottedleaf.moonrise.common.PlatformHooks;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import weft.MainEpoch;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.area.Here;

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
 * keeps the answer per chunk. For that the players have a place in the arrays below, by the {@link PlayerNumbers} of the level, and
 * {@link #log} says whose place has changed.</p>
 *
 * <p>Each area has one of its own that looks after its own players. Whatever is remembered from others, or for another one, is recognized: no two
 * of them ever have the same {@link #epoch} or {@link #layout}. Where a player of another area is near, nothing is remembered, because nobody would
 * tell this one what he does.</p>
 *
 * <p>Written by one thread, before the tracker starts or while no other thread looks at an entity. Any number of threads may
 * read it after that.</p>
 */
public final class ViewTracker {

    public static final Switch SWITCH = Switch.of("trackskip", true);

    /** The levels and the areas count together: an entity that gets into another area never finds the number of its last tracker there. */
    private static final AtomicLong LAST = new AtomicLong();
    private static final AtomicInteger LAST_LAYOUT = new AtomicInteger();

    final PlayerNumbers numbers;

    /** Never 0. */
    long epoch = LAST.incrementAndGet();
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
    int layout = LAST_LAYOUT.incrementAndGet();
    private int version; // of the numbers, when layout was changed
    /** Changes with everything about a player that is asked per entity: game mode, camera, hidden entities. */
    int conditions;
    /** Length of all bit sets. */
    int words;
    /** Whether the arrays are kept: not for a few players, for whom nobody asks. */
    boolean hasPlaces;
    double[] x = {};
    double[] z = {};
    /** Whose place or view distance has changed with the last {@link #stamp}. */
    long[] moved = {};
    /** The number of the player's cell of {@link #CELL} by {@link #CELL} blocks. */
    int[] cellX = {};
    int[] cellZ = {};
    /** The view distance in blocks. */
    int[] sendBlocks = {};
    double[] sendSquared = {};
    /** Who has a place here. */
    private long[] present = {};
    private long[] before = {};
    long[] spectators = {};
    /** Players who may have hidden something, or whose {@code canSee} is not the server's: they have to be asked. */
    long[] asked = {};
    boolean anySpectator;
    boolean anyAsked;
    // Whom these players have to be asked about. A plugin that hides a few players from everybody makes all of them such players.
    private final ObjectOpenHashSet<UUID> hidden = new ObjectOpenHashSet<>();
    private boolean anyOwnSee; // then about everybody
    private int hiddenAt = -1; // conditions

    /** Several threads look at entities now. Nothing here changes until they are done, only the audiences of the chunks are still brought up to date. */
    boolean shared;
    static final int CELL_SHIFT = Integer.getInteger("weft.audience.cell", 2);
    static final int CELL = 1 << CELL_SHIFT;

    private ServerLevel level;
    @Nullable
    private List<ServerPlayer> own;
    private int mainEpoch;
    private boolean foreignCode;
    private int rangeScale;

    public ViewTracker(final PlayerNumbers numbers) {
        this.numbers = numbers;
    }

    /** Whether anything needs this. */
    public static boolean enabled() {
        return PlayerNumbers.isNeeded();
    }

    /** Once per tick, before the tracker looks at the first entity of the level. */
    public void begin(final ServerLevel level) {
        this.begin(level, null);
    }

    /**
     * The same for an area.
     *
     * @param own its players, null for all of the level
     */
    public void begin(final ServerLevel level, @Nullable final List<ServerPlayer> own) {
        this.level = level;
        this.own = own;
        final boolean done = this.isAhead;
        this.isAhead = false;
        if (!done) {
            ++this.tick;
        } else if (this.keepsAhead && this.mainEpoch == MainEpoch.now() && !this.foreignCode) {
            if (Weft.VERIFY) {
                final long before = this.epoch;
                final long log = this.logged;
                this.scan();
                Verify.check("trackskip.ahead", before == this.epoch && log == this.logged, () -> "somebody has changed since another thread looked");
            }
            return;
        }
        this.scan();
    }

    /** Another thread has done the next {@link #begin} already. */
    private boolean isAhead;
    /** And nothing has changed since. */
    private boolean keepsAhead;

    /** Any thread, in the tick of the area while the thread that runs it waits: what {@link #begin} does. */
    void beginAhead(final ServerLevel level, @Nullable final List<ServerPlayer> own) {
        this.level = level;
        this.own = own;
        ++this.tick;
        this.scan();
        this.isAhead = true;
        this.keepsAhead = false;
    }

    /** Whoever runs the area, when it goes on. @param keeps false if something about the players may have changed that this one has to see */
    public void keepAhead(final boolean keeps) {
        if (this.isAhead) {
            this.keepsAhead = keeps;
            this.mainEpoch = MainEpoch.now(); // each thread has numbers of its own
        }
    }

    /** Main thread. Before several threads look at entities, and when they are done. */
    void setShared(final boolean shared) {
        if (shared) {
            this.refresh();
        }
        this.shared = shared;
    }

    /** Whether surely no player has a {@code canSee} of a plugin. An area with few players does not know. */
    boolean isServerOnly() {
        this.refresh();
        return this.wasServerOnly();
    }

    /** The same as it was when somebody last looked, for an area whose players may be others now. */
    boolean wasServerOnly() {
        return this.hasPlaces && !this.anyOwnSee;
    }

    /** Code of a plugin may have run that is not an event listener ({@link MainEpoch} notices those). */
    public void foreignCode() {
        this.foreignCode = true;
    }

    /** Listeners run within the tracker's work and may move players: notice it before the next entity, as Paper does. */
    void refresh() {
        if (!this.shared && (this.mainEpoch != MainEpoch.now() || this.foreignCode)) {
            this.scan();
        }
    }

    /** Whether the numbers or the arrays do not fit any more. Then everybody gets his place anew. */
    private boolean makeRoom(final int players) {
        final boolean hasPlaces = ChunkAudience.SWITCH.enabled() && (this.own == null || players >= ChunkAudience.CROWD / 2);
        final int version = this.numbers.version;
        final int words = this.numbers.words();
        if (version == this.version && words == this.words && hasPlaces == this.hasPlaces) {
            return false;
        }
        this.version = version;
        this.words = words;
        this.hasPlaces = hasPlaces;
        this.layout = LAST_LAYOUT.incrementAndGet();
        if (hasPlaces && this.x.length != words << 6) {
            final int size = words << 6;
            this.x = new double[size];
            this.z = new double[size];
            this.cellX = new int[size];
            this.cellZ = new int[size];
            this.sendBlocks = new int[size];
            this.sendSquared = new double[size];
            this.moved = new long[words];
            this.present = new long[words];
            this.before = new long[words];
            this.spectators = new long[words];
            this.asked = new long[words];
        }
        return hasPlaces;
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
                final ServerPlayer player = this.numbers.player((word << 6) + Long.numberOfTrailingZeros(left));
                if (player == null) { // has just left
                    continue;
                }
                final CraftPlayer bukkit = player.getBukkitEntity();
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

    public PlayerNumbers numbers() {
        return this.numbers;
    }

    /** Whether nobody but this one knows what the player does. Somebody who has just come belongs to nobody yet. */
    boolean isForeign(final ServerPlayer player) {
        final ViewTracker owner = player.weft$viewerState.owner;
        return owner != this && owner != null;
    }

    boolean isOwn(final ServerPlayer player) {
        return player.weft$viewerState.owner == this;
    }

    /** A bit set for the calling thread, until it asks for another one. */
    public long[] different() {
        final Here here = Here.now();
        if (here.different.length != this.words) {
            here.different = new long[this.words];
        }
        return here.different;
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
        final int number = this.numbers.number(player);
        return number >= 0 && number >> 6 < bits.length && (bits[number >> 6] & 1L << number) != 0L;
    }

    private void scan() {
        this.mainEpoch = MainEpoch.now();
        this.foreignCode = false;
        ++this.scan;
        if (++this.stamp == 0) {
            this.stamp = 1;
        }
        // All players that can be in the lists of the tracker. Unlike level.players(), nobody else changes this one.
        final Collection<ServerPlayer> players = this.own != null ? this.own : this.level.moonrise$getNearbyPlayers().weft$players();
        final boolean anew = this.makeRoom(players.size());
        final boolean places = this.hasPlaces;
        if (places) {
            Arrays.fill(this.moved, 0L);
            final long[] before = this.present;
            this.present = this.before;
            this.before = before;
            Arrays.fill(this.present, 0L);
        }
        this.anyHidden = false;
        final boolean usable = !this.level.paperConfig().entities.trackingRangeY.enabled;
        boolean changed = usable != this.usable;
        if (changed) { // the configuration was loaded again
            this.layout = LAST_LAYOUT.incrementAndGet();
        }
        this.usable = usable;
        double farthest = 0.0;

        for (final ServerPlayer player : players) {
            final ViewerState state = player.weft$viewerState;
            if (state.numbering != this.numbers) {
                continue; // has just left
            }
            state.scan = this.scan;
            final Object chunkLoader = player.moonrise$getChunkLoader();
            final boolean spectator = player.isSpectator();
            final Entity camera = player.getCamera();
            final int known = this.numbers.number(player);
            final int number = places && known >> 6 < this.words ? known : -1;
            if (number >= 0) {
                this.present[number >> 6] |= 1L << number;
            }
            if (chunkLoader == null) {
                // A plugin's fake player. No chunk counts as sent to it, so it sees nothing, wherever it is. But others see it.
                if (anew || state.owner != this || state.chunkLoader != null || state.spectator != spectator || state.camera != camera) {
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
            if (anew || state.owner != this || state.chunkLoader != chunkLoader || state.sendDistance != sendDistance
                || state.spectator != spectator || state.camera != camera || state.connection != player.connection
                || state.hiddenVersion != bukkit.weft$hiddenVersion
                || ownSee
                || !(moved < 1.0e12)) { // also NaN
                changed = true;
                if (known >= 0) {
                    this.numbers.update(known, player);
                }
                if (number >= 0) {
                    if (anew || state.owner != this || state.chunkLoader == null || state.spectator != spectator || state.camera != camera
                        || state.hiddenVersion != bukkit.weft$hiddenVersion || ownSee) {
                        this.setConditions(number, spectator, ownSee || bukkit.weft$hasHidden());
                    }
                    if (anew || state.owner != this || state.chunkLoader != chunkLoader || state.sendDistance != sendDistance || !(moved < 1.0e12)) {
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

        if (places) {
            this.lookForDeparted();
            if (this.hiddenAt != this.conditions) {
                this.collectHidden();
            }
        }
        if (this.version != this.numbers.version) { // somebody has another connection
            this.version = this.numbers.version;
            this.layout = LAST_LAYOUT.incrementAndGet();
        }

        this.travel += Math.sqrt(farthest);
        if (this.travel > 1.0e6) { // keep it precise
            this.travel = 0.0;
            changed = true;
        }
        final int rangeScale = this.level.getServer().getScaledTrackingDistance(1 << 16);
        if (rangeScale != this.rangeScale) {
            this.rangeScale = rangeScale;
            this.layout = LAST_LAYOUT.incrementAndGet();
            changed = true;
        }
        if (changed) {
            this.epoch = LAST.incrementAndGet();
        }
    }

    /** Players who have left the level, or are in another area now. */
    private void lookForDeparted() {
        for (int word = 0; word < this.words; ++word) {
            for (long left = this.before[word] & ~this.present[word]; left != 0L; left &= left - 1L) {
                final int number = (word << 6) + Long.numberOfTrailingZeros(left);
                this.setConditions(number, false, false);
                this.moved[word] |= left & -left;
                this.log(~number);
            }
        }
    }
}
