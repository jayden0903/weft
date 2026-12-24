package weft.skript;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.entity.Player;
import weft.Verify;
import weft.Weft;
import weft.entity.OnlinePlayers;

/** "all players", made again when somebody has come or gone. Only reachable weakly, so nobody is held by it. */
public final class Everybody {

    private static volatile WeakReference<Everybody> last = new WeakReference<>(null);

    private final OnlinePlayers list;
    private final int version;
    private final Player[] players;

    private Everybody(final OnlinePlayers list, final int version) {
        this.list = list;
        this.version = version;
        final Object[] now = list.toArray();
        this.players = new Player[now.length];
        for (int i = 0; i < now.length; ++i) {
            this.players[i] = ((ServerPlayer) now[i]).getBukkitEntity();
        }
    }

    /** In the order of the server. For somebody who does not write into it. Null if only the server itself can tell. */
    public static Player[] get() {
        if (!(MinecraftServer.getServer().getPlayerList().players instanceof final OnlinePlayers list)) {
            return null;
        }
        final int version = list.version();
        Everybody known = last.get();
        if (known == null || known.version != version || known.list != list) {
            known = new Everybody(list, version);
            last = new WeakReference<>(known);
        }
        final Player[] players = known.players;
        if (Weft.VERIFY) {
            final Object[] usual = org.bukkit.Bukkit.getOnlinePlayers().toArray();
            Verify.check("skript.everybody", Arrays.equals(players, usual) || version != list.version(), () -> players.length + " players instead of " + usual.length);
        }
        return players;
    }
}
