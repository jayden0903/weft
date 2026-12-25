package weft.area;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.patches.chunk_system.level.ChunkSystemServerLevel;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.List;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import weft.Switch;

/**
 * Whether the players are in places so far from each other that several threads can tick them without a team. While nobody helps no level is cut into areas, so there is nothing to ask for that: it is
 * estimated from where the players stand. {@link HelperChoice} wants to know it with few processors. There a trial in one crowded place costs a lot and hardly ever brings anything, and with players far
 * apart it is the other way round.
 *
 * <p>Players are put into squares of 4 x 4 chunks. Two squares are one place if the land around players in them could touch, or a third one is between them. So places are never smaller than areas are,
 * unless a plugin gives single players a longer view.</p>
 *
 * <p>Server thread only.</p>
 */
final class Spread {

    /** Off: with few processors it is always waited for. */
    private static final Switch SWITCH = Switch.of("areas.gain.spread", true);
    /** Chunks that are loaded around what two players see, and what the squares of {@link AreaMap} add. */
    private static final int AROUND = 11;
    private static final int SHIFT = 2;

    private Spread() {
    }

    /**
     * Whether at most half of all players are in one place.
     *
     * @param before what was said the last time. Then it stays so a little longer
     */
    static boolean isWide(final boolean before) {
        if (!SWITCH.on()) {
            return false;
        }
        int all = 0;
        int most = 0;
        for (final ServerLevel level : MinecraftServer.getServer().getAllLevels()) {
            final List<ServerPlayer> players = level.players();
            if (!players.isEmpty()) {
                final Long2IntMap squares = new Long2IntOpenHashMap();
                for (final ServerPlayer player : players) {
                    add(squares, player.chunkPosition().x, player.chunkPosition().z);
                }
                all += players.size();
                most = Math.max(most, most(squares, near(((ChunkSystemServerLevel)level).moonrise$getPlayerChunkLoader().getAPIViewDistance())));
            }
        }
        return isWide(all, most, before);
    }

    static boolean isWide(final int all, final int most, final boolean before) {
        return all > 1 && (before ? 10 * most <= 6 * all : 2 * most <= all);
    }

    /** Squares that are not further apart can be one area. */
    static int near(final int viewDistance) {
        return (2 * viewDistance + AROUND >> SHIFT) + 1;
    }

    /** One more player in this chunk. */
    static void add(final Long2IntMap squares, final int chunkX, final int chunkZ) {
        squares.mergeInt(CoordinateUtils.getChunkKey(chunkX >> SHIFT, chunkZ >> SHIFT), 1, Integer::sum);
    }

    /** So many players are in the place with the most. */
    static int most(final Long2IntMap squares, final int near) {
        final long[] keys = squares.keySet().toLongArray();
        int most = 0;
        int left = keys.length; // those before it belong to no place yet
        while (left > 0) {
            int here = squares.get(keys[--left]);
            for (int at = left; at >= left; --at) { // those from left on that were not looked at yet belong to this place
                final int x = CoordinateUtils.getChunkX(keys[at]);
                final int z = CoordinateUtils.getChunkZ(keys[at]);
                for (int i = left - 1; i >= 0; --i) {
                    final long other = keys[i];
                    if (Math.abs(CoordinateUtils.getChunkX(other) - x) <= near && Math.abs(CoordinateUtils.getChunkZ(other) - z) <= near) {
                        here += squares.get(other);
                        keys[i] = keys[--left];
                        keys[left] = other;
                    }
                }
            }
            most = Math.max(most, here);
        }
        return most;
    }
}
