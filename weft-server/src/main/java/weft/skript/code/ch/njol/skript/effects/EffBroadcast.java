package weft.skript.code.ch.njol.skript.effects;

import java.util.ArrayList;
import java.util.List;
import net.md_5.bungee.api.chat.BaseComponent;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.SkriptPatches;
import weft.skript.code.ch.njol.skript.expressions.ExprColoured;
import weft.skript.code.ch.njol.skript.lang.Expression;
import weft.skript.code.ch.njol.skript.lang.VariableString;
import weft.skript.code.ch.njol.skript.registrations.Classes;
import weft.skript.code.ch.njol.skript.util.Utils;
import weft.skript.code.ch.njol.skript.util.chat.BungeeConverter;
import weft.skript.code.ch.njol.skript.util.chat.ChatMessages;
import weft.skript.code.ch.njol.skript.util.chat.MessageComponent;
import weft.skript.effect.Broadcasts;
import weft.skript.effect.Letter;

public class EffBroadcast {

    private Expression<World> worlds;

    private native Expression<?>[] getMessages();

    private static native boolean dispatchEvent(String message, List<CommandSender> receivers);

    private native void weft$execute(Event event);

    @Replace
    public void execute(final Event event) {
        if (!SkriptPatches.SEND.on()) {
            this.weft$execute(event);
            return;
        }
        final List<CommandSender> receivers = new ArrayList<>();
        if (this.worlds == null) {
            receivers.addAll(Bukkit.getOnlinePlayers());
            receivers.add(Bukkit.getConsoleSender());
        } else {
            for (final World world : this.worlds.getArray(event)) {
                receivers.addAll(world.getPlayers());
            }
        }
        for (final Expression<?> message : this.getMessages()) {
            if ((Object) message instanceof VariableString) {
                final StringBuilder unformatted = new StringBuilder();
                final List<MessageComponent> parts = ((VariableString) (Object) message).getMessageComponents(event, unformatted);
                if (dispatchEvent(unformatted.toString(), receivers)) {
                    weft$send(receivers, BungeeConverter.convert(parts));
                }
            } else if ((Object) message instanceof final ExprColoured coloured && coloured.isUnsafeFormat()) {
                for (final Object value : message.getArray(event)) {
                    if (dispatchEvent(Utils.replaceChatStyles((String) value), receivers)) {
                        weft$send(receivers, BungeeConverter.convert(ChatMessages.parse((String) value)));
                    }
                }
            } else {
                for (final Object value : message.getArray(event)) {
                    final String text = value instanceof final String string ? string : Classes.toString(value);
                    if (dispatchEvent(Utils.replaceChatStyles(text), receivers)) {
                        receivers.forEach(receiver -> receiver.sendMessage(text));
                    }
                }
            }
        }
    }

    @Add
    private static void weft$send(final List<CommandSender> receivers, final BaseComponent[] text) {
        final Letter letter = new Letter(text);
        final List<Player> players = new ArrayList<>(receivers.size());
        for (final CommandSender receiver : receivers) {
            if (Broadcasts.isPlayer(receiver)) {
                players.add((Player) receiver);
            } else {
                letter.send(players, false);
                players.clear();
                receiver.spigot().sendMessage(letter.copy());
            }
        }
        letter.send(players, false);
    }
}
