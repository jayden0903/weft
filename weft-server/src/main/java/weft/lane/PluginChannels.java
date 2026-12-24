package weft.lane;

import com.mojang.logging.LogUtils;
import io.netty.channel.Channel;
import java.util.concurrent.ConcurrentLinkedQueue;
import javax.annotation.Nullable;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import weft.Weft;
import weft.area.Areas;
import weft.area.Here;
import weft.net.StockPipeline;
import weft.net.TapeConnection;
import weft.team.Team;
import weft.turn.Turn;

/**
 * Connections whose channel a plugin has replaced, as ProtocolLib does: whoever sends a packet runs its listeners, so only the main thread may. An area thread puts its packets down here and goes on.
 * The main thread sends them as soon as nobody waits for it, in the order in which they came, and before anything that it sends itself.
 *
 * <p>Packets that nobody listens to go past a ProtocolLib that Weft knows, from every thread. But as long as something for the same connection lies here, they lie down behind it.</p>
 */
public final class PluginChannels {

    private static final Logger LOGGER = LogUtils.getLogger();

    private record Sent(Connection connection, @Nullable Packet<?> packet, @Nullable PacketSendListener listener, boolean flush, int number) {
    }

    /** So many are sent before the main thread looks again whether somebody waits. */
    private static final int AT_ONCE = 8;

    private static final ConcurrentLinkedQueue<Sent> QUEUE = new ConcurrentLinkedQueue<>();
    /** The class that all channels of the server have. Whoever finds it null or another one looks closer. */
    @Nullable
    private static Class<?> stock;
    /** Main thread only: the turn in which it sends what lies here, null if it does not. A listener can reach for an area then, and until that rests the turns of others go on inside. */
    @Nullable
    private static Turn sending;
    private static long asked;

    private PluginChannels() {
    }

    /**
     * Before a packet, or without one a flush, goes to the channel of a connection. That is after the queue of the connection: what is not ready yet waits there, for the thread
     * that runs the player's area.
     * Without a packet and without {@code flush} those packets go that were not ready when they were sent.
     *
     * @param past whether it goes past the plugin, because nobody listens
     * @return whether the main thread will do it. If not, the caller goes on
     */
    public static boolean keep(final Connection connection, final boolean past, @Nullable final Packet<?> packet, @Nullable final PacketSendListener listener, final boolean flush) {
        return Areas.isAsking() && keepNow(connection, past, packet, listener, flush);
    }

    /** Whether the calling thread is the server thread and the channel a plugin's: while areas run it is the only one that hands packets to the code of a plugin, whatever area the player is in. */
    public static boolean isMains(@Nullable final Channel channel) {
        if (channel == null || channel.getClass() == stock || !Areas.isAsking()) {
            return false;
        }
        final Here here = Here.orNull();
        return here != null && !here.ofAreaThread && !StockPipeline.isStockChannel(channel);
    }

    private static boolean keepNow(final Connection connection, final boolean past, @Nullable final Packet<?> packet, @Nullable final PacketSendListener listener, final boolean flush) {
        final Channel channel = connection.channel;
        if (channel == null || channel.getClass() == stock) {
            return false;
        }
        final Here here = Here.orNull();
        if (here == null) {
            return false; // a thread of a plugin or of the network: as in Paper
        }
        if (StockPipeline.isStockChannel(channel)) {
            stock = channel.getClass();
            return false;
        }
        if (past && !connection.weft$door.hasKept()) {
            return false;
        }
        final boolean own = sending == here.turn; // from here, or from a listener that was called from here
        if (here.ofAreaThread || !own && (here.area != null && here.area.team != null // no code of a plugin while a team runs
            || sending != null && connection.weft$door.hasKept())) { // a turn inside of the sending: what its area has put down is still here
            TapeConnection.keep(connection);
            // The check of the order: listeners may drop the packet or send another one, but it must not come later than one that was sent after it.
            final int number = Weft.VERIFY && packet != null && !Team.isRunning() && Here.owns(connection.getPlayer()) ? connection.weft$lazySend.numberFor(true) : 0;
            QUEUE.add(new Sent(connection, packet, listener, flush, number));
            ++here.put;
            if (LaneTrace.ON) LaneTrace.packet(past ? "put down behind others" : "put down", packet);
            Lane.wakeMain();
            return true;
        }
        if (sending == null) {
            ++asked;
            send(Integer.MAX_VALUE);
        }
        return false;
    }

    /** Main thread: the plugin is asked for so many players at once. */
    public static void asks(final int players) {
        asked += players;
    }

    /** Main thread: how many packets it has sent itself through the channels of plugins, while areas run. */
    public static long asked() {
        return asked;
    }

    /**
     * Main thread, when nobody waits for it.
     *
     * @return whether there was anything
     */
    static boolean send() {
        return QUEUE.peek() != null && send(AT_ONCE) != 0;
    }

    /** Server thread: whether it sends for others now. Then the event loop has to read their tapes first. */
    public static boolean isSending() {
        return sending != null;
    }

    /** Verify mode, any tick thread: whether a listener that was called for a packet from here is what sends now. As in Paper that goes before the packet, so before those that lie here. */
    public static boolean isAhead() {
        final Here here = Here.orNull();
        return here != null && !here.ofAreaThread && sending == here.turn;
    }

    static boolean isWaiting() {
        return QUEUE.peek() != null;
    }

    /** Everything that is left. Main thread, when the areas are done. */
    public static void sendAll() {
        if (QUEUE.peek() != null) {
            send(Integer.MAX_VALUE);
        }
    }

    private static int send(final int most) {
        if (QUEUE.peek() == null) {
            return 0;
        }
        final int[] count = new int[1];
        final long trace = LaneTrace.ON ? System.nanoTime() : 0L;
        final Turn outer = sending; // null, but for the end of the areas or a team inside of a turn
        sending = Here.now().turn;
        try {
            Lane.own(() -> {
                for (Sent sent; count[0] < most && (sent = QUEUE.poll()) != null; ++count[0]) {
                    try {
                        sent.connection.weft$sendKept(sent.packet, sent.listener, sent.flush, sent.number);
                    } catch (final Throwable thrown) { // the turn that has sent it is over, and an error (a plugin made for another version) must not end the tick of the world
                        LOGGER.error("The channel of a plugin has thrown at a packet for {}", sent.connection.getLoggableAddress(MinecraftServer.getServer().logIPs()), thrown);
                    } finally {
                        TapeConnection.given(sent.connection);
                    }
                }
            });
        } finally {
            sending = outer;
        }
        LaneStats.packets(count[0]);
        if (LaneTrace.ON) LaneTrace.time("send packets put down", System.nanoTime() - trace);
        return count[0];
    }
}
