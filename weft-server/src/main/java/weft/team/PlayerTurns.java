package weft.team;

import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Items;
import weft.entity.PlayerIndex;
import weft.Weft;
import weft.Switch;
import weft.area.Area;
import weft.area.AreaRun;
import weft.area.Areas;
import weft.area.Crew;
import weft.area.Here;
import weft.lane.PluginTurns;

/**
 * The second half of the players' turns: {@code ServerPlayer.doTick}, which Paper runs in the loop over the connections. Here all players of a level have it at the same time,
 * and those that can touch the same item, mob or player keep their order. What the loop does for a connection afterwards also belongs to the turn if it only counts something of that
 * connection ({@link ServerGamePacketListenerImpl#weft$rest}). Sending or kicking stays there.
 */
public final class PlayerTurns {

    private static final Switch SWITCH = Switch.of("team.players", true);
    /** Fewer are not worth it. */
    static final int LEAST = Integer.getInteger("weft.team.leastPlayers", 16);
    /** Another thread for so many. */
    private static final int PLAYERS_FOR_A_THREAD = 12;

    /** {@code file,passes,every}: writes when each turn began, how long it took and who ran it, for so many passes. */
    private static final String[] DUMP = System.getProperty("weft.team.dumpPlayers", "").split(",");
    private static int dumped;

    private static final Switch REST = Switch.of("team.playersRest", true);
    /**
     * The block entities of a crowded area run on the server thread beside the second halves of players who are nowhere near one. With 400 players in a town it saves 0.05 to 0.1 ms of 2.6 on 6 and on 8
     * threads.
     */
    private static final Switch BESIDE_BLOCKS = Switch.of("crowd.blocks", true);
    /** For how many connections nothing is left to do in this tick. Main thread. */
    private static int rested;

    private PlayerTurns() {
    }

    /** A level is done, and soon it is the turn of the second halves: the threads stay awake if there are many of them. {@link #run} lets them sleep again. */
    public static boolean soon(final MinecraftServer server) {
        if (Team.ALONE || !Team.isWorthwhile() || !SWITCH.on()) {
            return false;
        }
        for (final ServerLevel level : server.getAllLevels()) {
            if (level.players().size() >= LEAST) {
                Crew.hold(threadsFor(server.getPlayerCount()) - 1);
                return true;
            }
        }
        return false;
    }

    /** Main thread, before the loop over the connections. */
    public static void run(final MinecraftServer server) {
        if (!Team.isWorthwhile() || !SWITCH.on() || server.getPlayerCount() < LEAST && !Team.ALONE) {
            Crew.release();
            return;
        }
        if (!Team.ALONE) {
            Crew.hold(threadsFor(server.getPlayerCount()) - 1);
        }
        try {
            runLevels(server);
        } finally {
            Crew.release();
        }
    }

    private static int threadsFor(final int players) {
        return Team.rotated() != 0 ? Team.rotated() : LEAST <= 1 ? Crew.teamSize() : Math.min(Crew.teamSize(), 1 + players / PLAYERS_FOR_A_THREAD);
    }

    private static void runLevels(final MinecraftServer server) {
        rested = 0;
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
                Team.run(here, here.area, new Players(players.toArray(ServerPlayer[]::new), LoudTurns.SWITCH.on() ? PlayerCalls.calling(players) : null, null, null), threadsFor(players.size()));
            } finally {
                here.leave();
                Areas.end();
            }
        }
    }

    /** Whether nothing is left to do for any of so many connections. Asked once per tick, by the loop over them. */
    public static boolean areAllDone(final int connections) {
        final int done = rested;
        rested = 0;
        return done == connections && connections != 0;
    }

    /** The same, only together with it, for what the turns of the entities have sent: the server thread takes it to the players before the block entities, instead of at the end of that pass. */
    private static final Switch BESIDE_SENDS = Switch.of("crowd.entitysends", true);

    /** At the end of the turns of the entities, see {@link weft.net.TapeStrips#keep}. */
    static boolean canSendBesideHalves(final Area area) {
        return BESIDE_SENDS.on() && canGoBesideBlocks(area, false); // asked again before they go
    }

    /**
     * Whether the second halves of a crowded area can begin while its block entities run. Main thread, before both.
     *
     * <p>Two waits become one, and the plan of the second halves is made meanwhile. The result is that of one after the other: whoever is near a block entity, looks into one or does something that is not
     * only his own waits until they are over ({@link Players#isHeld}), and so does everybody who wants the write right or calls a plugin.</p>
     */
    public static boolean canGoBesideBlocks(final Area area) {
        return canGoBesideBlocks(area, true);
    }

    private static boolean canGoBesideBlocks(final Area area, final boolean looksAgain) {
        return BESIDE_BLOCKS.on() && area.ownsLists() && Team.canHaveWorkBefore() && SWITCH.on() && area.connections.size() >= LEAST && area.route.shares(Route.PLAYERS) && !area.comparesEach() && threadsFor(area.connections.size()) > 1
            && !area.tickers().isEmpty() && area.blocksNear(looksAgain).areAllNear(area.level.getGameTime());
    }

    /**
     * The same for the players of a crowded area. Main thread, which runs it.
     *
     * @param blocks what the main thread does first while the others begin, or null, see {@link #canGoBesideBlocks}
     * @return whether they have had their turns. {@link #over} wants to know it afterwards. If not, nobody has done the other thing either
     */
    public static boolean run(final Here here, final Area area, @Nullable final Runnable blocks) {
        if (!Team.isWorthwhile() || !SWITCH.on() || area.connections.size() < LEAST && !Team.ALONE || !area.route.shares(Route.PLAYERS) || area.comparesEach() && !area.playersWorth.wantsTeam()) {
            return false;
        }
        final long x15p = weft.Timings.start();
        final List<ServerPlayer> players = new ArrayList<>(area.connections.size());
        for (final Connection connection : area.connections) {
            if (connection.isConnected() && connection.getPacketListener() instanceof final ServerGamePacketListenerImpl listener && !PluginTurns.isOfPlugin(connection, listener)) {
                players.add(listener.player);
            }
        }
        if (LoudTurns.SWITCH.on()) {
            return players.size() >= LEAST && Team.run(here, area, new Players(players.toArray(ServerPlayer[]::new), PlayerCalls.calling(players), null, null), threadsFor(players.size()));
        }
        final ServerPlayer[] team = PlayerCalls.without(players);
        weft.Timings.end(weft.Timings.Phase.X_PLAYERS_LIST, x15p);
        return team.length >= LEAST && Team.run(here, area, new Players(team, null, blocks, blocks == null ? null : area.blocksNear(false)), threadsFor(team.length));
    }

    /** The loop over the connections of a crowded area is over: where plugins hear many turns, it is compared how long it takes with a team and without. */
    public static void over(final Area area, final boolean byTeam, final long nanos) {
        if (area.comparesEach() && area.playersRestUntil - Team.passes() <= 0 && area.connections.size() >= LEAST) {
            area.playersWorth.compare(nanos, byTeam, Crew.parallelism());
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

    /**
     * The player whose turn this thread runs while others run those of other players, or null. Paper moves a player in his turn and puts him back at the end of it. Nobody else has seen
     * him elsewhere, so until then {@link PlayerIndex} says where he was before.
     */
    @Nullable
    public static ServerPlayer inTurn() {
        return Team.isRunningPlayers() && Here.now().turn.entity instanceof final ServerPlayer player ? player : null;
    }

    /** Goes after what a turn takes now, but not after a single one that had to wait. */
    static int cost(final int before, final int now) {
        return before == 0 ? now : now > before ? Math.min(now, before + (before >> 1) + 2000) : Math.max(now, before - (before >> 2) - 500);
    }

    private static final class Players extends Round {

        private final ServerPlayer[] players;
        /** By place: whether nothing is left to do for the connection. */
        private final boolean[] rested;

        /** For the dump: start, nanoseconds and thread of each turn, or null. */
        @Nullable
        private final long[] times;

        /** By place: whether he is about to call a plugin. Null if nobody is. */
        @Nullable
        private final boolean[] loud;

        @Nullable
        private final Runnable before;
        @Nullable
        private final BlocksNear near;

        private Players(final ServerPlayer[] players, @Nullable final boolean[] loud, @Nullable final Runnable before, @Nullable final BlocksNear near) {
            this.players = players;
            this.loud = loud;
            this.before = before;
            this.near = near;
            this.rested = new boolean[players.length];
            this.times = DUMP.length == 3 && MinecraftServer.currentTick % Integer.parseInt(DUMP[2]) == 0 && dumped < Integer.parseInt(DUMP[1]) ? new long[players.length * 3] : null;
        }

        @Override
        void over(final Plan plan, final int threads, final long nanos) {
            if (Weft.VERIFY) {
                for (final ServerPlayer player : this.players) {
                    player.weft$stands = null;
                }
            }
            for (final boolean rested : this.rested) {
                PlayerTurns.rested += rested ? 1 : 0;
            }
            if (this.times == null) {
                return;
            }
            ++dumped;
            final long begun = System.nanoTime() - nanos;
            final StringBuilder out = new StringBuilder("P " + MinecraftServer.currentTick + ' ' + this.players.length + ' ' + threads + ' ' + nanos + '\n');
            for (int i = 0; i < this.players.length; ++i) {
                out.append(i).append(' ').append(this.players[i].getScoreboardName()).append(' ').append(this.times[i * 3] - begun).append(' ').append(this.times[i * 3 + 1]).append(' ').append(this.times[i * 3 + 2]).append(' ');
                for (int node = plan.followers[i]; node != -1; node = plan.nextFollower(node)) {
                    out.append(plan.followerTurn(node)).append(',');
                }
                out.append('\n');
            }
            try {
                java.nio.file.Files.writeString(java.nio.file.Path.of(DUMP[0]), out, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            } catch (final java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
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

        @Nullable
        @Override
        Runnable before() {
            return this.before;
        }

        /**
         * Whoever is where a block entity can do something, has a menu open, goes through a portal, draws a map of the land, or has written something that is not his own in the last tick, which most who
         * do that do again. This is for the order of what plugins and players see. If somebody is missed here he waits in the middle of his turn, for the write right or for the server thread.
         */
        @Override
        boolean isHeld(final int place, final double[] boxes) {
            final ServerPlayer player = this.players[place];
            return player.containerMenu != player.inventoryMenu || player.weft$hadRight == MinecraftServer.currentTick - 1 || player.portalProcess != null
                || player.getMainHandItem().is(Items.FILLED_MAP) || player.getOffhandItem().is(Items.FILLED_MAP) || this.near.meets(boxes, place);
        }

        @Override
        boolean isLoud(final int place) {
            return this.loud != null && this.loud[place];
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
            if (Weft.VERIFY) {
                player.weft$stands = player.position();
            }
            final boolean isTimed = PlayerPlan.COST.on() && (MinecraftServer.currentTick + player.getId() & 3) == 0;
            final long start = this.times == null && !isTimed ? 0L : System.nanoTime();
            try {
                player.connection.tick();
                if (REST.on() && player.connection.player == player) {
                    this.rested[player.weft$turnPlace] = player.connection.weft$rest();
                }
            } catch (final Throwable thrown) {
                player.weft$secondHalfFailure = thrown; // the loop over the connections kicks for that
            }
            if (isTimed) {
                player.weft$turnCost = cost(player.weft$turnCost, (int)Math.min(System.nanoTime() - start, 1_000_000L));
            }
            if (Here.now().turn.member.hasRight) {
                player.weft$hadRight = MinecraftServer.currentTick;
            }
            final PlayerIndex.Slot slot = player.weft$playerSlot;
            if (slot != null) {
                slot.settle(player.getX(), player.getY(), player.getZ());
            }
            if (Weft.VERIFY) {
                player.weft$stands = player.position();
            }
            if (this.times != null) {
                final int index = player.weft$turnPlace * 3;
                this.times[index] = start;
                this.times[index + 1] = System.nanoTime() - start;
                this.times[index + 2] = Crew.slot();
            }
        }
    }
}
