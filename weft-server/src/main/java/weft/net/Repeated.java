package weft.net;

import java.util.List;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ServerPlayer;

/**
 * A packet of which the server makes one for each player, all with the same content: a text that somebody sends to one player after the other.
 * It is encoded once. Every player has his own entry on the {@link Tape}, so it stays in order with everything else that is sent in between.
 */
public final class Repeated {

    private final SharedPacket packet;

    /** @param packet nothing in it changes any more */
    public Repeated(final Packet<?> packet) {
        this.packet = new SharedPacket(packet, true);
    }

    /**
     * As {@code connection.send} for this player.
     *
     * @return false if the caller has to do it, with a packet that nobody else gets
     */
    public boolean send(final ServerPlayer player) {
        final Tape tape = Tape.here();
        if (tape == null || !tape.isOpen()) {
            return false;
        }
        final PlayerNumbers numbers = player.serverLevel().getChunkSource().chunkMap.weft$numbers;
        final int number = numbers.number(player);
        return number >= 0 && numbers.connections()[number] == player.connection && tape.shareOwn(numbers, Audience.only(number), this.packet);
    }

    /** The same for several players, one entry for all of them. False also if they are not all in one level, or one of them is in the list twice. */
    public boolean send(final List<ServerPlayer> players) {
        final Tape tape = Tape.here();
        if (tape == null || !tape.isOpen()) {
            return false;
        }
        final PlayerNumbers numbers = players.get(0).serverLevel().getChunkSource().chunkMap.weft$numbers;
        final Audience audience = numbers.audience(players);
        return audience != null && audience.size() == players.size() && tape.shareOwn(numbers, audience, this.packet);
    }
}
