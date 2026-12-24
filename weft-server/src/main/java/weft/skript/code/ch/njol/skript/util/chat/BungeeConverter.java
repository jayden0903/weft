package weft.skript.code.ch.njol.skript.util.chat;

import java.util.List;
import net.md_5.bungee.api.chat.BaseComponent;

public class BungeeConverter {

    public static native BaseComponent[] convert(List<MessageComponent> origins);

    public static native BaseComponent[] convert(MessageComponent[] origins);
}
