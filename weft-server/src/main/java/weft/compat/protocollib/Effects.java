package weft.compat.protocollib;

import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import weft.Switch;
import weft.area.Here;
import weft.net.Audience;
import weft.net.PlayerNumbers;
import weft.net.Tape;

/** Particles for everybody near a place: one packet on the {@link Tape} in place of one for each player. */
public final class Effects {

    private static final Switch SWITCH = Switch.of("particletape", true);

    private Effects() {
    }

    /**
     * Sends the packet to those of the players for whom {@code ServerLevel.sendParticles} would send it.
     *
     * @return how many they are, -1 if the caller has to do it
     */
    public static int particles(
        final ServerLevel level, final List<ServerPlayer> players, @Nullable final Entity sender, final boolean far,
        final double x, final double y, final double z, final Packet<?> packet
    ) {
        if (!SWITCH.on() || players.size() < 2) {
            return -1;
        }
        final Tape tape = Tape.here(); // of the area that this thread runs
        if (tape == null || !tape.isOpen()) {
            return -1;
        }
        final double limit = Mth.square(far ? 512.0 : 32.0);
        final Audience audience;
        final int count;
        final PlayerNumbers numbers = level.getChunkSource().chunkMap.weft$numbers;
        final List<ServerPlayer> near = Here.now().receivers;
        try {
            for (int i = 0; i < players.size(); ++i) {
                final ServerPlayer player = players.get(i);
                if (sender != null && !player.weft$canSee(sender)) {
                    continue;
                }
                if (player.level() == level && player.blockPosition().distToCenterSqr(x, y, z) < limit) {
                    near.add(player);
                }
            }
            count = near.size();
            if (count == 0) {
                return 0;
            }
            audience = numbers.audience(near);
        } finally {
            near.clear();
        }
        if (audience == null || audience.size() != count) { // somebody is in the list twice
            return -1;
        }
        return tape.broadcast(numbers, packet, audience) ? count : -1;
    }
}
