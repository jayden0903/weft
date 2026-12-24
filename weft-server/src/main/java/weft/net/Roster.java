package weft.net;

import java.util.concurrent.atomic.AtomicLongArray;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.network.ServerPlayerConnection;

/**
 * The players that the numbers in an {@link Audience} stand for. The players never change, so a packet that is written
 * later still finds the ones it was meant for.
 */
public final class Roster {

    static final class Bits {

        private final AtomicLongArray words;

        Bits(final int size) {
            this.words = new AtomicLongArray(size + 63 >> 6);
        }

        long word(final int index) {
            return index < this.words.length() ? this.words.get(index) : 0L;
        }

        void set(final int number, final boolean value) {
            final long bit = 1L << number;
            if (value) {
                this.words.getAndAccumulate(number >> 6, bit, (word, mask) -> word | mask);
            } else {
                this.words.getAndAccumulate(number >> 6, bit, (word, mask) -> word & ~mask);
            }
        }

        boolean isAny() {
            for (int i = 0; i < this.words.length(); ++i) {
                if (this.words.get(i) != 0L) {
                    return true;
                }
            }
            return false;
        }

        boolean any(final Audience audience) {
            for (int i = 0, words = audience.words(); i < words; ++i) {
                if ((audience.word(i) & this.word(i)) != 0L) {
                    return true;
                }
            }
            return false;
        }
    }

    final ServerPlayerConnection[] players;
    final TapeConnection[] connections;
    /** Who has to get every packet through his own {@code send}. */
    final Bits direct;
    final Bits wantsPackets;
    /** Null if ProtocolLib watches none of them. */
    @javax.annotation.Nullable
    final weft.compat.protocollib.Injections injections; // Weft - heavy

    /** See {@link PlayerNumbers#roster}. */
    Roster(final PlayerNumbers numbers) {
        final ServerPlayerConnection[] players = this.players = numbers.connections(); // never written again
        this.connections = new TapeConnection[players.length];
        this.direct = new Bits(players.length);
        this.wantsPackets = new Bits(players.length);
        final weft.compat.protocollib.Injection[] injections = new weft.compat.protocollib.Injection[players.length]; // Weft - heavy
        for (int i = 0; i < players.length; ++i) {
            if (players[i] == null) {
                continue;
            }
            // Somebody who has just gone to another level has his place in the roster there.
            final TapeConnection connection = players[i].getClass() == ServerGamePacketListenerImpl.class && numbers.isCurrent(i, players[i])
                ? TapeConnection.of(((ServerGamePacketListenerImpl) players[i]).connection) : null;
            this.connections[i] = connection;
            if (connection == null) {
                this.direct.set(i, true);
                continue;
            }
            injections[i] = connection.injection; // Weft - heavy
            // First the place, then the question: another thread does it the other way round.
            connection.place = new TapeConnection.Place(this.direct, this.wantsPackets, i);
            if (!connection.isReady() || ((ServerGamePacketListenerImpl) players[i]).processedDisconnect) {
                this.direct.set(i, true);
            }
            if (connection.wantsPackets) {
                this.wantsPackets.set(i, true);
            }
        }
        this.injections = weft.compat.protocollib.Injections.of(players, injections); // Weft - heavy
    }

    /** Whether a plugin has put another channel into one of the connections since. */
    boolean isOutdated() {
        for (int i = 0; i < this.players.length; ++i) {
            final TapeConnection connection = this.connections[i];
            if (connection != null && connection.connection.channel != connection.seen) {
                return true;
            }
        }
        return false;
    }
}
