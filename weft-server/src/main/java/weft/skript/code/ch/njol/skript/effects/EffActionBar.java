package weft.skript.code.ch.njol.skript.effects;

import java.util.ArrayList;
import java.util.List;
import net.md_5.bungee.api.ChatMessageType;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import weft.compat.ClassTemplate.Replace;
import weft.skript.SkriptPatches;
import weft.skript.code.ch.njol.skript.lang.Expression;
import weft.skript.code.ch.njol.skript.util.chat.ChatMessages;
import weft.skript.effect.Broadcasts;
import weft.skript.effect.Letter;

public class EffActionBar {

    private Expression<String> message;
    private Expression<Player> recipients;

    private native void weft$execute(Event event);

    @Replace
    protected void execute(final Event event) {
        if (!SkriptPatches.SEND.on()) {
            this.weft$execute(event);
            return;
        }
        final String text = this.message.getSingle(event);
        if (text == null) {
            return;
        }
        final Letter letter = ChatMessages.weft$letter(text, true);
        final List<Player> players = new ArrayList<>();
        for (final Player player : this.recipients.getArray(event)) {
            if (Broadcasts.isPlayer(player)) {
                players.add(player);
            } else { // whatever a plugin does there comes after the ones before
                letter.send(players, true);
                players.clear();
                player.spigot().sendMessage(ChatMessageType.ACTION_BAR, letter.copy());
            }
        }
        letter.send(players, true);
    }
}
