package weft.net;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerPlayerConnection;
import weft.Switch;
import weft.Weft;
import weft.area.Here;
import weft.team.Team;

/**
 * Gives the players of one level the numbers that an {@link Audience} is made of. All areas of the level use the same numbers, so what is
 * remembered by number stays right when a player walks from one area into another.
 *
 * <p>Changed under the lock of this object. The arrays are never written again: any thread may read them, and a packet that was written for the
 * players of an array still finds them when it is sent.</p>
 */
public final class PlayerNumbers {

    public static final Switch FOREIGN = Switch.of("tape.foreign", true);

    private volatile ServerPlayerConnection[] connections = new ServerPlayerConnection[64];
    private volatile ServerPlayer[] players = new ServerPlayer[64];
    /** Changes when a number that is in use gets another meaning, or when there are more numbers. */
    volatile int version;
    private final IntArrayList left = new IntArrayList();
    private long[] taken = new long[1]; // also those that are in left
    @Nullable
    private volatile Roster roster;

    /** Server thread, once per tick before the first tracker of the level starts: who has left makes room, and a plugin may have replaced a channel. */
    public void begin() {
        if (!this.left.isEmpty()) {
            synchronized (this) {
                for (int i = 0; i < this.left.size(); ++i) {
                    final int number = this.left.getInt(i);
                    this.taken[number >> 6] &= ~(1L << number);
                }
                this.left.clear();
            }
        }
        final Roster roster = this.roster;
        if (roster != null && roster.isOutdated()) {
            this.roster = null;
        }
    }

    /** The player enters the level, before he is in any list of {@code NearbyPlayers}. */
    public synchronized void join(final ServerPlayer player) {
        final ViewerState state = player.weft$viewerState;
        if (state.numbering != null) { // does not happen, a player is in one level
            ++state.numbering.version;
            state.numbering.leave(player);
        }
        int number = 0;
        while (number < this.players.length && (this.taken[number >> 6] & 1L << number) != 0L) {
            ++number;
        }
        final int size = number == this.players.length ? number * 2 : this.players.length;
        if (size != this.players.length) {
            this.taken = Arrays.copyOf(this.taken, size >> 6);
            ++this.version;
        }
        this.taken[number >> 6] |= 1L << number;
        final ServerPlayer[] players = Arrays.copyOf(this.players, size);
        players[number] = player;
        this.players = players;
        state.number = number;
        state.owner = null; // the next look of his area compares everything
        state.numbering = this;
        this.setConnection(number, player.connection, size);
    }

    /** The player has left the level and all lists of {@code NearbyPlayers}. */
    public synchronized void leave(final ServerPlayer player) {
        final ViewerState state = player.weft$viewerState;
        if (state.numbering != this) {
            return;
        }
        final int number = state.number;
        state.numbering = null;
        state.owner = null;
        final ServerPlayer[] players = this.players.clone();
        players[number] = null;
        this.players = players;
        this.setConnection(number, null, players.length);
        this.left.add(number); // nobody else gets it in this tick
    }

    private void setConnection(final int number, @Nullable final ServerPlayerConnection connection, final int size) {
        if (size != this.connections.length || this.connections[number] != connection) {
            final ServerPlayerConnection[] connections = Arrays.copyOf(this.connections, size);
            connections[number] = connection;
            this.connections = connections;
        }
    }

    /** By the thread of his area: the player may have got another connection. */
    void update(final int number, final ServerPlayer player) {
        if (this.connections[number] != player.connection) {
            synchronized (this) {
                if (this.players[number] == player) {
                    this.setConnection(number, player.connection, this.players.length);
                    ++this.version;
                }
            }
        }
    }

    /** Length of all bit sets. */
    int words() {
        return this.players.length >> 6;
    }

    /**
     * The connections by number. A player who comes, goes or changes his connection makes a new array. A number that became free goes to somebody
     * else after the next {@link #begin} at the earliest.
     */
    public ServerPlayerConnection[] connections() {
        return this.connections;
    }

    @Nullable
    ServerPlayer player(final int number) {
        final ServerPlayer[] players = this.players;
        return number < players.length ? players[number] : null;
    }

    /** The number of the player in this level, or -1. */
    public int number(final ServerPlayer player) {
        final ViewerState state = player.weft$viewerState;
        return state.numbering == this ? state.number : -1;
    }

    /** Whether the connection with this number has not got another one since. */
    boolean isCurrent(final int number, final ServerPlayerConnection connection) {
        final ServerPlayer player = this.player(number);
        return player != null && player.connection == connection && this.number(player) == number;
    }

    /** These players as an audience, or null if one of them has no number here or not the connection that belongs to it. */
    @Nullable
    public Audience audience(final List<ServerPlayer> players) {
        final ServerPlayerConnection[] connections = this.connections;
        final long[] bits = new long[connections.length >> 6];
        for (int i = 0, size = players.size(); i < size; ++i) {
            if (!this.add(players.get(i), connections, bits)) {
                return null;
            }
        }
        return Audience.of(bits);
    }

    /** The same for the viewers of an entity in a set of a plugin, which has to be read each time. Null too if there are not several, or not on the server thread. */
    @Nullable
    public Audience audienceOf(final Set<ServerPlayerConnection> viewers) {
        if (viewers.size() < 2 || !Here.onServerThread() || Team.isRunning() || TapeStrip.isOpen()) {
            return null;
        }
        final long[] bits = new long[this.words()];
        return this.numbers(viewers, bits) ? Audience.of(bits) : null;
    }

    /** Writes the number of the player into the bit set, which has a bit for each of {@link #connections()}. False if he has none, or not this connection. */
    public boolean add(final ServerPlayer player, final ServerPlayerConnection[] connections, final long[] bits) {
        final int number = this.number(player);
        if (number < 0 || number >= connections.length || player.connection == null || connections[number] != player.connection) {
            return false;
        }
        bits[number >> 6] |= 1L << number;
        return true;
    }

    /** Writes the numbers of these connections into the empty bit set. False if one of them has none. */
    boolean numbers(final Iterable<ServerPlayerConnection> viewers, final long[] bits) {
        final ServerPlayerConnection[] connections = this.connections;
        for (final ServerPlayerConnection viewer : viewers) {
            final ServerPlayer player = viewer.getPlayer();
            final int number = player == null ? -1 : this.number(player);
            if (number < 0 || number >> 6 >= bits.length || connections[number] != viewer) {
                return false;
            }
            bits[number >> 6] |= 1L << number;
        }
        return true;
    }

    /** Verify mode: whether the numbers stand for exactly these connections. */
    boolean areAll(final Audience audience, final Iterable<ServerPlayerConnection> viewers) {
        final long[] bits = new long[Math.max(this.words(), audience.words())];
        if (!this.numbers(viewers, bits)) {
            return false;
        }
        return Audience.of(bits).sameAs(audience);
    }

    /** What the event loops have to know about these connections. Made once for all tapes. */
    Roster roster() {
        final Roster roster = this.roster;
        return roster != null && roster.players == this.connections ? roster : this.makeRoster();
    }

    private Roster makeRoster() {
        synchronized (Roster.class) { // a connection has one place, whichever level asks
            Roster roster = this.roster;
            if (roster == null || roster.players != this.connections) {
                this.roster = roster = new Roster(this);
            }
            return roster;
        }
    }

    /** Server thread, while nobody writes to a tape: nobody holds on to connections of long ago. */
    void forgetRoster() {
        this.roster = null;
    }

    static boolean isNeeded() {
        return ViewTracker.SWITCH.enabled() || ChunkAudience.SWITCH.enabled() || Tape.SWITCH.enabled() || Weft.VERIFY;
    }
}
