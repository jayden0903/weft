package weft.net;

import com.mojang.authlib.GameProfile;
import com.mojang.logging.LogUtils;
import java.util.List;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import org.slf4j.Logger;
import weft.Switch;

/**
 * Spreads leaves over ticks by the time they take, as {@link JoinQueue} does with joins. When a proxy or a line breaks, the connections of all players end in one moment, and Paper takes all of them
 * out of the world in the next tick: the quit event, their files, their chunks.
 *
 * <p>For a player who has to wait, everything happens as if the server had noticed the end of the connection a little later: nothing is sent to him any more and nothing comes from him, but he still
 * stands in the world, as anybody does whose line is dead. One leave is always done at once and whole, with the event and everything that a plugin finds after it.</p>
 *
 * <p>Nobody waits longer than the plugins are there: {@link #finish} runs before they are switched off, at the stop and at a reload.</p>
 *
 * <p>Whoever is kicked does not come here. Whoever logs in with the name of a player who waits finds him gone, and he takes no place on a full server.</p>
 *
 * <p>Main thread only.</p>
 */
public final class LeaveQueue {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Switch SWITCH = Switch.of("leave.queue", true);

    /** Time for leaves in a tick. The one that uses it up is finished. */
    private static final long BUDGET = Long.getLong("weft.leave.budgetMs", 15L) * 1_000_000L;
    /** All who wait are gone after about so many ticks, and if there are so many that it takes more time in each of them. */
    private static final int TICKS = 60;

    private static int tick;
    private static long spent;
    private static long budget = BUDGET;
    /** Who were left waiting in this tick. */
    private static int left;
    /** Who wait now. */
    private static int waiting;
    /** How long a leave takes. */
    private static long average = 5_000_000L;

    private LeaveQueue() {
    }

    private static void startTick() {
        final int now = MinecraftServer.currentTick;
        if (tick != now) {
            // enough for those who are left from the last tick: fewer and fewer, so it is measured at the largest number
            budget = left == 0 || tick != now - 1 ? BUDGET : Math.max(budget, left * average / TICKS);
            tick = now;
            spent = 0L;
            left = 0;
        }
    }

    /** The connection has ended. @return whether that is left to the next tick; if not, the caller goes on with {@link #leave} */
    public static boolean hasToWait(final Connection connection) {
        if (!(connection.getPacketListener() instanceof ServerGamePacketListenerImpl) || connection.weft$hasLeft()) { // who was kicked has left already
            return false;
        }
        startTick();
        if (spent < budget || !SWITCH.on()) {
            return false;
        }
        ++left;
        if (!connection.weft$waitsToLeave) {
            connection.weft$waitsToLeave = true;
            ++waiting;
        }
        return true;
    }

    public static void leave(final Connection connection) {
        if (connection.weft$waitsToLeave) {
            connection.weft$waitsToLeave = false;
            --waiting;
        }
        if (!(connection.getPacketListener() instanceof ServerGamePacketListenerImpl) || connection.weft$hasLeft()) {
            connection.handleDisconnection();
            return;
        }
        final long start = System.nanoTime();
        try {
            connection.handleDisconnection();
        } finally {
            final long took = System.nanoTime() - start;
            spent += took;
            average += (took - average) / 8L;
        }
    }

    /** Before somebody logs in: who has the same id or name is gone, and so are as many others as the server has too many. */
    public static void beforeLogin(final PlayerList list, final GameProfile profile) {
        if (waiting == 0) {
            return;
        }
        for (final ServerPlayer player : List.copyOf(list.players)) {
            if (waits(player) && (player.getUUID().equals(profile.getId()) || player.getScoreboardName().equalsIgnoreCase(profile.getName()))) {
                leave(player.connection.connection);
            }
        }
        if (list.players.size() >= list.maxPlayers) {
            for (final ServerPlayer player : List.copyOf(list.players)) {
                if (list.players.size() < list.maxPlayers) {
                    break;
                }
                if (waits(player)) {
                    leave(player.connection.connection);
                }
            }
        }
    }

    /** Before the plugins are switched off: whoever waits leaves now, as listeners would not hear of him afterwards. In the order of the connections, as in a tick. */
    public static void finish(final List<Connection> connections) {
        if (waiting == 0) {
            return;
        }
        final Connection[] all;
        synchronized (connections) {
            all = connections.toArray(new Connection[0]);
        }
        for (final Connection connection : all) {
            if (connection.weft$waitsToLeave) {
                try {
                    leave(connection);
                } catch (final Exception exception) { // the others, and the worlds, still have to be saved
                    LOGGER.error("Failed to take {} out of the game", connection.getPlayer() == null ? "a player" : connection.getPlayer().getScoreboardName(), exception);
                }
            }
        }
    }

    private static boolean waits(final ServerPlayer player) {
        return player.connection != null && player.connection.connection.weft$waitsToLeave;
    }
}
