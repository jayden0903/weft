package weft.skript.code.net.kyori.adventure.text.serializer.bungeecord;

import net.kyori.adventure.text.Component;
import net.md_5.bungee.api.chat.BaseComponent;

/** Skript brings its own. */
public final class BungeeComponentSerializer {

    public native Component deserialize(BaseComponent[] input);
}
