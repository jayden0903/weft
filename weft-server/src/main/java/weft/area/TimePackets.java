package weft.area;

import java.util.List;
import net.minecraft.network.protocol.game.ClientboundSetTimePacket;
import net.minecraft.server.level.ServerPlayer;

/**
 * The time of a level for its players, once a second for each. Paper sends it before the levels tick, and has to look at every player for that. Here the area of a player does it before anything
 * else, with the time that Paper would have sent.
 *
 * @param all for those who see the time of the level
 */
public record TimePackets(int tick, ClientboundSetTimePacket all, long dayTime, long gameTime, boolean daylight) {

    /** As in {@code MinecraftServer.tickChildren}. Whoever runs the area. */
    void send(final List<ServerPlayer> players) {
        for (int i = 0; i < players.size(); ++i) {
            final ServerPlayer player = players.get(i);
            if ((this.tick + player.getId()) % 20 != 0 || player.connection == null) {
                continue;
            }
            final boolean relative = player.relativeTime;
            final long time = (relative ? this.dayTime : this.dayTime - this.dayTime % 24000L) + player.timeOffset; // as getPlayerTime, but the level is one tick further now
            player.connection.send((relative || !this.daylight) && time == this.dayTime ? this.all : new ClientboundSetTimePacket(this.gameTime, time, relative && this.daylight));
        }
    }
}
