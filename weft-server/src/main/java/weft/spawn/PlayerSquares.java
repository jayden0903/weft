package weft.spawn;

import net.minecraft.server.level.ServerPlayer;

/** A player and two squares of chunks around him: in one he counts as near for spawning, in the other he counts the mobs. */
@FunctionalInterface
public interface PlayerSquares {

    void accept(ServerPlayer player, int nearX, int nearZ, int nearRadius, int countX, int countZ, int countRadius);
}
