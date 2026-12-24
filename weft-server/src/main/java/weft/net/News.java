package weft.net;

import io.netty.channel.EventLoop;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.server.MinecraftServer;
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
    private static long lastFlush = System.nanoTime();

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

    /** A packet for this connection has been handed over without a flush. */
    public static void add(final Connection connection) {
        if (!connection.weft$hasNews) {
            connection.weft$hasNews = true;
            WAITING.add(connection);
        }
    }

    /** There is something on the {@link Tape}. */
    static void addTape() {
        onTape = true;
    }

    public static boolean isEmpty() {
        return WAITING.isEmpty() && !onTape;
    }

    /** How long the main thread may sleep before it has to call {@link #flushIfDue}. */
    public static long timeLeft() {
        return lastFlush + DELAY - System.nanoTime();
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
        lastFlush = System.nanoTime();
    }
}
