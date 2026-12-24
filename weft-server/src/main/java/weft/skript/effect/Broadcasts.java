package weft.skript.effect;

import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.craftbukkit.util.CraftChatMessage;
import org.bukkit.entity.Player;
import weft.net.Repeated;

/**
 * What a script sends to several players, or to one after the other. The server makes a text and a packet of it for each of them; here it is one of each,
 * see {@link Repeated}. Everybody gets the same packets in the same order.
 */
public final class Broadcasts {

    /** Titles come again and again. Two threads that write to one place do no harm. */
    private record Headline(String text, Repeated packet) {
    }

    private static final Headline[] TITLES = new Headline[64]; // powers of two
    private static final Headline[] SUBTITLES = new Headline[64];

    private Broadcasts() {
    }

    /** Whether this is a player of the server itself, not something of a plugin that only looks like one. */
    public static boolean isPlayer(final Object receiver) {
        return receiver != null && receiver.getClass() == CraftPlayer.class;
    }

    /** Whether somebody is in the list more than once. */
    public static boolean anyTwice(final List<Player> players) {
        final int size = players.size();
        if (size < 2) {
            return false;
        }
        final Set<Player> known = new ReferenceOpenHashSet<>(size);
        for (int i = 0; i < size; ++i) {
            if (!known.add(players.get(i))) {
                return true;
            }
        }
        return false;
    }

    /** {@code sendTitle} for each of them, all {@link #isPlayer}. */
    public static void title(final List<Player> players, @Nullable final String title, @Nullable final String subtitle, final int fadeIn, final int stay, final int fadeOut) {
        if (players.isEmpty()) {
            return;
        }
        send(players, new Repeated(new ClientboundSetTitlesAnimationPacket(fadeIn, stay, fadeOut)), () -> new ClientboundSetTitlesAnimationPacket(fadeIn, stay, fadeOut));
        if (title != null) {
            send(players, headline(title, TITLES, ClientboundSetTitleTextPacket::new), () -> new ClientboundSetTitleTextPacket(CraftChatMessage.fromString(title)[0]));
        }
        if (subtitle != null) {
            send(players, headline(subtitle, SUBTITLES, ClientboundSetSubtitleTextPacket::new), () -> new ClientboundSetSubtitleTextPacket(CraftChatMessage.fromString(subtitle)[0]));
        }
    }

    private static Repeated headline(final String text, final Headline[] known, final Function<Component, Packet<?>> packet) {
        final int hash = text.hashCode();
        final int place = (hash ^ hash >>> 6 ^ hash >>> 12) & known.length - 1;
        final Headline found = known[place];
        if (found != null && found.text.equals(text)) {
            return found.packet;
        }
        final Repeated made = new Repeated(packet.apply(CraftChatMessage.fromString(text)[0]));
        known[place] = new Headline(text, made);
        return made;
    }

    /**
     * Everybody gets the packet, in this order and after everything that was sent before.
     *
     * @param own the packet of one player, if he needs an object that nobody else has
     */
    static void send(final List<Player> players, final Repeated packet, final Supplier<Packet<?>> own) {
        final int size = players.size();
        final List<ServerPlayer> receivers = new ArrayList<>(size);
        boolean oneLevel = true;
        for (int i = 0; i < size; ++i) {
            final ServerPlayer player = ((CraftPlayer) players.get(i)).getHandle();
            if (player.connection != null) {
                receivers.add(player);
                oneLevel &= player.level() == receivers.get(0).level();
            }
        }
        if (receivers.size() > 1 && oneLevel && packet.send(receivers)) {
            return;
        }
        for (int i = 0; i < receivers.size(); ++i) {
            final ServerPlayer player = receivers.get(i);
            if (!packet.send(player)) {
                player.connection.send(own.get());
            }
        }
    }
}
