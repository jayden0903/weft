package weft.skript.effect;

import java.util.List;
import javax.annotation.Nullable;
import net.md_5.bungee.api.chat.BaseComponent;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import org.bukkit.entity.Player;
import weft.net.Repeated;
import weft.text.BungeeText;
import weft.text.PluginText;

/**
 * A text of a script, ready to be sent: read once by Skript, translated once for the server, one packet for everybody. A script that tells all players
 * something in a loop makes the same text for each of them.
 */
public final class Letter {

    private final BaseComponent[] parts; // nobody else gets them, plugins may change theirs
    // Two threads that both make one do no harm.
    private Repeated chat;
    private Repeated bar;
    private net.kyori.adventure.text.Component display;

    public Letter(final BaseComponent[] parts) {
        this.parts = parts;
    }

    /** {@code spigot().sendMessage} with this text for each of them, all {@link Broadcasts#isPlayer}. */
    public void send(final List<Player> players, final boolean aboveHotbar) {
        Repeated packet = aboveHotbar ? this.bar : this.chat;
        if (packet == null) {
            packet = new Repeated(this.packet(aboveHotbar));
            if (aboveHotbar) {
                this.bar = packet;
            } else {
                this.chat = packet;
            }
        }
        Broadcasts.send(players, packet, () -> this.packet(aboveHotbar));
    }

    /** The text for whoever is no player of the server, to do with as he likes. */
    public BaseComponent[] copy() {
        final BaseComponent[] copy = new BaseComponent[this.parts.length];
        for (int i = 0; i < copy.length; ++i) {
            copy[i] = this.parts[i].duplicate();
        }
        return copy;
    }

    private ClientboundSystemChatPacket packet(final boolean aboveHotbar) {
        return new ClientboundSystemChatPacket(BungeeText.toServer(this.parts), aboveHotbar);
    }

    /** For something in the world that shows it. Null if only the serializer that the plugin brings along can translate it. */
    @Nullable
    public net.kyori.adventure.text.Component display() {
        net.kyori.adventure.text.Component text = this.display;
        if (text == null) {
            this.display = text = PluginText.fromBungee(this.parts);
        }
        return text;
    }

    /** Verify mode: whether the text would be read in the same way now. */
    boolean sameAs(final BaseComponent[] parts) {
        return weft.text.SameText.same(BungeeText.toServer(parts), BungeeText.toServer(this.parts));
    }
}
