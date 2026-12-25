package weft.net;

import io.netty.channel.EventLoop;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.world.entity.EntityType;
import weft.Switch;

/**
 * What players are told between two ticks because somebody else has moved or done something, such as the sound of his
 * steps. Paper flushes every such packet on its own, once per listener. Here they wait until the main thread has nothing
 * else to do, and after the last ones have been flushed for a few milliseconds. What a player gets as an answer to his
 * own packet is flushed at once, as before. So is a packet of which a handler in the pipeline wants to know when it has been
 * written: an anti-cheat sends one of its own then, and that has to come directly behind it.
 *
 * <p>Main thread only.</p>
 */
public final class News {

    public static final Switch SWITCH = Switch.of("newsflush", true);

    /** Goes with every packet that waits. It is not told anything. */
    public static final PacketSendListener WAITS = new PacketSendListener() {
    };

    private static final long DELAY = Long.getLong("weft.net.newsDelayMillis", 10L) * 1_000_000L;
    private static final Runnable WAKE = () -> {
    };

    private static final List<Connection> WAITING = new ArrayList<>();
    private static final List<EventLoop> LOOPS = new ArrayList<>();
    private static boolean onTape;
    private static boolean soon; // something that waits is more than scenery
    private static long lastFlush = System.nanoTime();
    /** Whether the wait becomes longer if the network threads are busy. */
    private static final Switch LOAD = Switch.of("newsflush.load", true);
    private static final double BUSY = 0.5, FULL = 0.9;
    private static final double LONGEST = 5.0; // times as long, which is a tick
    private static final long LONGEST_WAIT = 50_000_000L;
    private static long delay = DELAY;
    private static final Switch SCENERY = Switch.of("newsflush.scenery", true);
    private static final double SCENERY_WAITS = 2.5; // times as long

    private News() {
    }

    /** Main thread, outside of a tick: whether a packet for this player does not have to be flushed at once. */
    public static boolean mayWait(final PacketListener receiver) {
        if (!SWITCH.on()) {
            return false;
        }
        final PacketListener sender = PacketUtils.weft$sender();
        return sender != null && sender != receiver;
    }

    /**
     * Server thread, once a second. In a crowd every flush between two ticks goes to all players, and what the network threads have to do for it is most of their work if a plugin looks
     * at every packet. If one of them is more than half busy, answers wait for these flushes, so there are fewer of them, and none at all when it is full.
     *
     * @param busy the share of a core that the busiest network thread needs
     */
    static void look(final double busy) {
        final double much = LOAD.on() ? Math.clamp((busy - BUSY) / (FULL - BUSY), 0.0, 1.0) : 0.0;
        delay = (long) (DELAY * (1.0 + much * (LONGEST - 1.0)));
    }

    /** A packet for this connection has been handed over without a flush. */
    public static void add(final Connection connection, final Packet<?> packet) {
        if (!connection.weft$hasNews) {
            connection.weft$hasNews = true;
            WAITING.add(connection);
        }
        soon = soon || !isScenery(packet);
    }

    /** There is something on the {@link Tape}, and whether it is more than scenery. */
    static void addTape(final boolean more) {
        onTape = true;
        soon |= more;
    }

    /**
     * Whether a packet only says how somebody else looks or sounds: that he swings his arm, that a block gets cracks. What he does himself, his place above all, the players see at the end of a tick,
     * and nobody can react to these. An item that lies there because a block was broken belongs to them. In a crowd there is such a packet at any moment, and each time all players would be flushed.
     */
    static boolean isScenery(final Packet<?> packet) {
        return packet instanceof ClientboundAnimatePacket || packet instanceof ClientboundBlockDestructionPacket || packet instanceof ClientboundSoundPacket
            || packet instanceof ClientboundSoundEntityPacket || packet instanceof ClientboundLevelEventPacket || packet instanceof ClientboundSetEquipmentPacket
            || packet instanceof ClientboundLevelParticlesPacket || packet instanceof final ClientboundBundlePacket bundle && isItem(bundle);
    }

    /** Whether it makes an item or an orb appear. Everything else that can appear between two ticks may be a shot. */
    private static boolean isItem(final ClientboundBundlePacket bundle) {
        final Iterator<Packet<? super ClientGamePacketListener>> packets = bundle.subPackets().iterator();
        return packets.hasNext() && packets.next() instanceof final ClientboundAddEntityPacket entity && (entity.getType() == EntityType.ITEM || entity.getType() == EntityType.EXPERIENCE_ORB);
    }

    public static boolean isEmpty() {
        return WAITING.isEmpty() && !onTape;
    }

    /** How long the main thread may sleep before it has to call {@link #flushIfDue}. */
    public static long timeLeft() {
        return lastFlush + (soon || !SCENERY.on() ? delay : Math.min((long) (delay * SCENERY_WAITS), LONGEST_WAIT)) - System.nanoTime();
    }

    public static void flushIfDue() {
        if (!isEmpty() && timeLeft() <= 0L) {
            flush();
        }
    }

    /** A tick begins. At its end everything is flushed anyway, but it may take long. */
    public static void beforeTick(final MinecraftServer server) {
        if (!isEmpty() && timeLeft() < (long) (server.getCurrentSmoothedTickTime() * 1.0E6F)) {
            flush();
        }
    }

    /** At the end of a tick everybody has been flushed. */
    public static void afterTick() {
        for (final Connection connection : WAITING) {
            connection.weft$hasNews = false;
        }
        WAITING.clear();
        onTape = false;
        soon = false;
        lastFlush = System.nanoTime();
    }

    private static void flush() {
        if (onTape) {
            onTape = false;
            Tape.MAIN.flushNews();
        }
        for (final Connection connection : WAITING) {
            connection.weft$hasNews = false;
            final EventLoop loop = connection.weft$flushNews();
            if (loop != null && !LOOPS.contains(loop)) {
                LOOPS.add(loop);
            }
        }
        WAITING.clear();
        for (final EventLoop loop : LOOPS) {
            loop.execute(WAKE);
        }
        LOOPS.clear();
        soon = false;
        lastFlush = System.nanoTime();
    }
}
