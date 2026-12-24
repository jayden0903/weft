package weft.skript.code.ch.njol.skript.effects;

import java.util.ArrayList;
import java.util.List;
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
import weft.skript.code.ch.njol.skript.util.chat.BungeeConverter;
import weft.skript.code.ch.njol.skript.util.chat.ChatMessages;
import weft.skript.code.ch.njol.skript.util.chat.MessageComponent;
import weft.skript.effect.Broadcasts;
import weft.skript.effect.Letter;
import weft.skript.effect.Letters;
import weft.skript.effect.PrivateField;

public class EffMessage {

    private Expression<CommandSender> recipients;
    private Expression<Player> sender;

    // of VariableString: the text if it is always the same, else its texts and expressions, and how the texts look
    @Add
    private static final PrivateField weft$simple = PrivateField.of(VariableString.class, "simpleUnformatted");
    @Add
    private static final PrivateField weft$strings = PrivateField.of(VariableString.class, "stringsUnformatted");
    @Add
    private static final PrivateField weft$components = PrivateField.of(VariableString.class, "components");

    private native Expression<?>[] getMessages();

    private native String toString(Object object);

    private native void weft$execute(Event event);

    /** For everybody the same text, so it is made once. Who is no player of the server gets it as before, at the same place in the order. */
    @Replace
    protected void execute(final Event event) {
        if (this.sender != null || !SkriptPatches.SEND.on()) {
            this.weft$execute(event);
            return;
        }
        final CommandSender[] receivers = this.recipients.getArray(event);
        final List<Player> players = new ArrayList<>();
        for (final Expression<?> message : this.getMessages()) {
            final boolean string = (Object) message instanceof VariableString;
            final boolean trusted = !string && (Object) message instanceof final ExprColoured coloured && coloured.isUnsafeFormat();
            Object[] values = null;
            Letter[] letters = null; // what the players get
            for (final CommandSender receiver : receivers) {
                final boolean player = receiver instanceof Player;
                if (player && string) {
                    if (letters == null) {
                        letters = new Letter[] {weft$letter((VariableString) (Object) message, event)};
                    }
                } else if (values == null) {
                    weft$send(players, letters);
                    values = message.getArray(event);
                }
                if (!player) {
                    weft$send(players, letters);
                    for (final Object value : values) {
                        receiver.sendMessage(this.toString(value));
                    }
                    continue;
                }
                if (letters == null) {
                    letters = new Letter[values.length];
                    for (int i = 0; i < letters.length; ++i) {
                        letters[i] = trusted ? ChatMessages.weft$letter((String) values[i], true) : ChatMessages.weft$letter(this.toString(values[i]), false);
                    }
                }
                if (Broadcasts.isPlayer(receiver)) {
                    players.add((Player) receiver);
                } else {
                    weft$send(players, letters);
                    for (final Letter letter : letters) {
                        ((Player) receiver).spigot().sendMessage(letter.copy());
                    }
                }
            }
            weft$send(players, letters);
        }
    }

    /** {@code getMessageComponents} as something to send. The expressions are asked in the same order, each once. */
    @Add
    private static Letter weft$letter(final VariableString text, final Event event) {
        final Object[] strings = (Object[]) weft$strings.get(text);
        if (strings == null) {
            return ChatMessages.weft$letter((String) weft$simple.get(text), true);
        }
        final String[] values = new String[strings.length];
        for (int i = 0; i < strings.length; ++i) {
            if (strings[i] instanceof final Expression<?> expression) {
                values[i] = Classes.toString(expression.getArray(event), true, text.weft$mode());
            }
        }
        final int state = ChatMessages.weft$state();
        final Letter last = Letters.Filled.find((Letters.Filled) text.weft$sent, values, state, () -> BungeeConverter.convert(weft$fill(text, strings, values)));
        if (last != null) {
            return last;
        }
        final Letter letter = new Letter(BungeeConverter.convert(weft$fill(text, strings, values)));
        text.weft$sent = new Letters.Filled(values, state, letter);
        return letter;
    }

    /** What {@code getMessageComponents} does with the texts of the expressions. */
    @Add
    private static List<MessageComponent> weft$fill(final VariableString text, final Object[] strings, final String[] values) {
        final MessageComponent[] components = (MessageComponent[]) weft$components.get(text);
        final List<MessageComponent> message = new ArrayList<>(components.length);
        int part = -1;
        boolean literal = false;
        for (final MessageComponent component : components) {
            if (component != null) {
                final MessageComponent copy = component.copy();
                if (!message.isEmpty()) {
                    ChatMessages.copyStyles(message.get(message.size() - 1), copy);
                }
                message.add(copy);
                literal = true;
                continue;
            }
            part += literal ? 2 : 1;
            literal = false;
            if (strings[part] instanceof final ExprColoured coloured && coloured.isUnsafeFormat()) {
                message.addAll(ChatMessages.parse(values[part]));
                continue;
            }
            for (final MessageComponent plain : ChatMessages.fromParsedString(values[part])) {
                if (!message.isEmpty()) {
                    ChatMessages.copyStyles(message.get(message.size() - 1), plain);
                }
                message.add(plain);
            }
        }
        return message;
    }

    @Add
    private static void weft$send(final List<Player> players, final Letter[] letters) {
        if (letters != null && letters.length > 1 && Broadcasts.anyTwice(players)) { // he gets all of them and then all of them again
            for (final Player player : players) {
                for (final Letter letter : letters) {
                    letter.send(List.of(player), false);
                }
            }
        } else if (!players.isEmpty()) {
            for (final Letter letter : letters) {
                letter.send(players, false);
            }
        }
        players.clear();
    }
}
