package weft.player;

import net.minecraft.server.level.ServerPlayer;
import weft.Switch;
import weft.area.Areas;

/**
 * The first tick of a player reads the block at his eyes. {@link JoinChunks} asks for that chunk early, but when many join on a busy machine it is not always there, and then the server thread stands still until
 * it is, up to 200 ms, and all areas with it. With areas his first tick comes when the chunk is there: he does not see anything yet, and nobody else needs his tick. Without areas it is as in Paper.
 */
public final class FirstTick {

    private static final Switch SWITCH = Switch.of("join.later", true);
    /** After so many ticks the server waits for the chunk as in Paper. */
    private static final int MOST_TICKS = 40;

    private FirstTick() {
    }

    /** @param waited for how many ticks he has waited already */
    public static boolean isLater(final ServerPlayer player, final int waited) {
        return Areas.ENABLED && waited < MOST_TICKS && SWITCH.on() && player.serverLevel().weft$chunk(player.getBlockX() >> 4, player.getBlockZ() >> 4) == null;
    }
}
