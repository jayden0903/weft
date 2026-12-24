package weft.skript.code.org.skriptlang.skript.bukkit.misc.expressions;

import net.kyori.adventure.text.Component;
import weft.skript.code.net.kyori.adventure.text.serializer.bungeecord.BungeeComponentSerializer;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.Event;
import weft.Weft;
import weft.compat.ClassTemplate.Replace;
import weft.skript.SkriptPatches;
import weft.skript.code.ch.njol.skript.classes.Changer.ChangeMode;
import weft.skript.code.ch.njol.skript.lang.Expression;
import weft.skript.code.ch.njol.skript.util.chat.BungeeConverter;
import weft.skript.code.ch.njol.skript.util.chat.ChatMessages;
import weft.text.PluginText;

public class ExprTextOf {

    private static boolean IS_RUNNING_PAPER;
    private static BungeeComponentSerializer serializer;

    public native Expression<?> getExpr();

    private native void weft$change(Event event, Object[] delta, ChangeMode mode);

    @Replace
    public void change(final Event event, final Object[] delta, final ChangeMode mode) {
        if (delta == null || !IS_RUNNING_PAPER || serializer == null || !SkriptPatches.TEXT.on()) {
            this.weft$change(event, delta, mode);
            return;
        }
        final String value = delta.length == 1 ? String.valueOf((String) delta[0]) : String.join("\n", java.util.Arrays.copyOf(delta, delta.length, String[].class));
        Component text = null;
        for (final Object object : this.getExpr().getArray(event)) {
            if (object instanceof final TextDisplay display) {
                if (text == null) { // nobody can change it, so all may have the same
                    text = ChatMessages.weft$letter(value, true).display();
                    if (text == null) {
                        text = serializer.deserialize(BungeeConverter.convert(ChatMessages.parseToArray(value)));
                    } else if (Weft.VERIFY) {
                        PluginText.verify(text, serializer.deserialize(BungeeConverter.convert(ChatMessages.parseToArray(value))));
                    }
                }
                display.text(text);
            }
        }
    }
}
