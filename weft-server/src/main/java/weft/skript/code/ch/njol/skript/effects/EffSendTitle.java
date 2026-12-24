package weft.skript.code.ch.njol.skript.effects;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.SkriptPatches;
import weft.skript.code.ch.njol.skript.lang.Expression;
import weft.skript.code.ch.njol.skript.util.Timespan;
import weft.skript.effect.Broadcasts;

public class EffSendTitle {

    private static boolean TIME_SUPPORTED;
    private Expression<String> title;
    private Expression<String> subtitle;
    private Expression<Player> recipients;
    private Expression<Timespan> fadeIn;
    private Expression<Timespan> stay;
    private Expression<Timespan> fadeOut;

    private native void weft$execute(Event event);

    @Add
    private static int weft$ticks(final Expression<Timespan> time, final Event event) {
        final Timespan span = time == null ? null : time.getSingle(event);
        return span == null ? -1 : (int) span.getAs(Timespan.TimePeriod.TICK);
    }

    @Replace
    protected void execute(final Event event) {
        if (!TIME_SUPPORTED || !SkriptPatches.SEND.on()) {
            this.weft$execute(event);
            return;
        }
        final String title = this.title != null ? this.title.getSingle(event) : null;
        final String subtitle = this.subtitle != null ? this.subtitle.getSingle(event) : null;
        final int fadeIn = weft$ticks(this.fadeIn, event);
        final int stay = weft$ticks(this.stay, event);
        final int fadeOut = weft$ticks(this.fadeOut, event);
        final List<Player> players = new ArrayList<>();
        for (final Player player : this.recipients.getArray(event)) {
            if (Broadcasts.isPlayer(player)) {
                players.add(player);
            } else {
                Broadcasts.title(players, title, subtitle, fadeIn, stay, fadeOut);
                players.clear();
                player.sendTitle(title, subtitle, fadeIn, stay, fadeOut);
            }
        }
        Broadcasts.title(players, title, subtitle, fadeIn, stay, fadeOut);
    }
}
