package weft.team;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import weft.Switch;
import weft.area.Area;
import weft.area.AreaRun;
import weft.area.Areas;
import weft.area.Crew;
import weft.area.Here;
import weft.lane.PluginTurns;

/**
 * The second half of the players' turns: {@code ServerPlayer.doTick}, which Paper runs in the loop over the connections. Here all players of a level have it at the same time,
 * and those that can touch the same item, mob or player keep their order. What the loop does for a connection afterwards, as kicking who does not answer, stays there.
 */
public final class PlayerTurns {

    private static final Switch SWITCH = Switch.of("team.players", true);
    /** Fewer are not worth it. */
    static final int LEAST = Integer.getInteger("weft.team.leastPlayers", 16);

    private PlayerTurns() {
    }

    /** Main thread, before the loop over the connections. */
    public static void run(final MinecraftServer server) {
        if (!Team.isWorthwhile() || !SWITCH.on() || server.getPlayerCount() < LEAST && !Team.ALONE) {
            return;
        }
        if (!Team.ALONE) {
            Crew.hold();
        }
        try {
            runLevels(server);
        } finally {
            Crew.release();
        }
    }

    private static void runLevels(final MinecraftServer server) {
        final List<Connection> connections = server.getConnection().getConnections();
        final Here here = Here.now();
        for (final ServerLevel level : server.getAllLevels()) {
            if (level.players().size() < LEAST && !Team.ALONE || level.players().isEmpty() || level.weft$areas.isDivided()) { // else they have their turns with their area
                continue;
            }
            final List<ServerPlayer> players = new ArrayList<>(level.players().size());
            synchronized (connections) {
                for (final Connection connection : connections) {
                    if (!connection.isConnecting() && connection.isConnected() && connection.getPacketListener() instanceof final ServerGamePacketListenerImpl listener
                        && listener.player.level() == level && !PluginTurns.isOfPlugin(connection, listener)) {
                        players.add(listener.player);
                    }
                }
            }
            if (players.isEmpty()) {
                continue;
            }
            Areas.begin(false);
            here.enter(level.weft$areas.all().get(0));
            try {
                Team.run(here, here.area, new Players(players.toArray(ServerPlayer[]::new)));
            } finally {
                here.leave();
                Areas.end();
            }
        }
    }

    /** The same for the players of a crowded area. Main thread, which runs it. */
    public static void run(final Here here, final Area area) {
        if (!Team.isWorthwhile() || !SWITCH.on() || area.connections.size() < LEAST && !Team.ALONE) {
            return;
        }
        final List<ServerPlayer> players = new ArrayList<>(area.connections.size());
        for (final Connection connection : area.connections) {
            if (connection.isConnected() && connection.getPacketListener() instanceof final ServerGamePacketListenerImpl listener && !PluginTurns.isOfPlugin(connection, listener)) {
                players.add(listener.player);
            }
        }
        if (!players.isEmpty()) {
            Team.run(here, area, new Players(players.toArray(ServerPlayer[]::new)));
        }
    }

    /** At the front of the listener's tick: whether its first part has already been done in this tick. Throws what was thrown there. */
    public static boolean isDone(final ServerPlayer player) {
        if (player.weft$secondHalf != MinecraftServer.currentTick || isRunning()) {
            return false;
        }
        final Throwable failure = player.weft$secondHalfFailure;
        if (failure != null) {
            player.weft$secondHalfFailure = null;
            throw Team.<RuntimeException>unchecked(failure);
        }
        return true;
    }

    /** Whether only the first part of the listener's tick is wanted. */
    public static boolean isRunning() {
        return Team.isRunningPlayers();
    }

    private static final class Players extends Round {

        private final ServerPlayer[] players;

        private Players(final ServerPlayer[] players) {
            this.players = players;
        }

        @Override
        int size() {
            return this.players.length;
        }

        @Override
        Entity at(final int place) {
            return this.players[place];
        }

        @Override
        boolean isOfPlayers() {
            return true;
        }

        @Override
        long seed(final Area area) {
            return AreaRun.connectionSeed(area);
        }

        @Override
        void turn(final Entity entity) {
            final ServerPlayer player = (ServerPlayer)entity;
            if (player.connection.player != player) {
                return; // gone in the turn of somebody else
            }
            player.weft$secondHalf = MinecraftServer.currentTick;
            try {
                player.connection.tick();
            } catch (final Throwable thrown) {
                player.weft$secondHalfFailure = thrown; // the loop over the connections kicks for that
            }
        }
    }
}
