package weft.world;

import ca.spottedleaf.moonrise.common.list.ReferenceList;
import java.util.Arrays;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerPlayer;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The players to whom a chunk was sent, in the same order as in Paper's {@link ReferenceList}, which decides who gets a packet first. That one has a hash table beside the list to find a player. In a crowd each
 * change of it goes to several places in memory and asks other players for their hash. Here a player is looked for from the start, 16 of them in each line of the cache.
 *
 * <p>The loader adds a player only if the chunk was not in his own set, so nobody looks for him then.</p>
 */
public final class SentPlayers {

    private static final Switch SWITCH = Switch.of("chunkloader.players", true);
    private static final ServerPlayer[] NONE = {};

    /** Null if there is only the list here. */
    @Nullable
    private final ReferenceList<ServerPlayer> original = !SWITCH.enabled() || Weft.VERIFY ? new ReferenceList<>(NONE) : null;
    private ServerPlayer[] players = NONE;
    private int size;

    public int size() {
        return SWITCH.enabled() ? this.size : this.original.size();
    }

    /** The first {@link #size()} are the players. */
    public ServerPlayer[] raw() {
        return SWITCH.enabled() ? this.players : this.original.getRawDataUnchecked();
    }

    public boolean contains(final ServerPlayer player) {
        return SWITCH.enabled() ? this.find(player) >= 0 : this.original.contains(player);
    }

    /** @return false if he is in it already. Without the original list that is not looked at */
    public boolean add(final ServerPlayer player) {
        final boolean added = this.original == null || this.original.add(player);
        if (SWITCH.enabled() && added) {
            if (this.size == this.players.length) {
                this.players = Arrays.copyOf(this.players, Math.max(4, this.size * 2));
            }
            this.players[this.size] = player;
            ++this.size;
            this.verify();
        }
        return added;
    }

    /** The last one takes his place. */
    public boolean remove(final ServerPlayer player) {
        final boolean removed = this.original != null && this.original.remove(player);
        if (!SWITCH.enabled()) {
            return removed;
        }
        final int index = this.find(player);
        if (index < 0) {
            return false;
        }
        final int last = --this.size;
        this.players[index] = this.players[last];
        this.players[last] = null;
        this.verify();
        return true;
    }

    private int find(final ServerPlayer player) {
        final ServerPlayer[] players = this.players;
        for (int i = 0, size = this.size; i < size; ++i) {
            if (players[i] == player) {
                return i;
            }
        }
        return -1;
    }

    private void verify() {
        if (Weft.VERIFY) {
            Verify.check("chunkloader.players", Arrays.equals(this.players, 0, this.size, this.original.getRawDataUnchecked(), 0, this.original.size()), () -> this.size + " players, not " + this.original.size() + " in the same order");
        }
    }
}
