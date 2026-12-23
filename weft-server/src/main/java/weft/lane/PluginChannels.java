package weft.lane;

import io.netty.channel.Channel;
import java.util.concurrent.ConcurrentLinkedQueue;
import javax.annotation.Nullable;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import weft.area.Areas;
import weft.area.Here;
import weft.net.StockPipeline;

/**
 * Connections whose channel a plugin has replaced, as ProtocolLib does: whoever sends a packet runs its listeners, so only the main thread may. An area thread puts its packets down here and goes on.
 * The main thread sends them as soon as nobody waits for it, in the order in which they came, and before anything that it sends itself.
 */
public final class PluginChannels {

    private record Sent(Connection connection, @Nullable Packet<?> packet, @Nullable PacketSendListener listener, boolean flush) {
    }

    /** So many are sent before the main thread looks again whether somebody waits. */
    private static final int AT_ONCE = 8;

    private static final ConcurrentLinkedQueue<Sent> QUEUE = new ConcurrentLinkedQueue<>();
    /** The class that all channels of the server have. Whoever finds it null or another one looks closer. */
    @Nullable
    private static Class<?> stock;
    /** Main thread only. */
    private static boolean sending;

    private PluginChannels() {
    }

    /**
     * The first line of {@link Connection#send(Packet, PacketSendListener, boolean)}, and without a packet of {@link Connection#flushChannel}.
     *
     * @return whether the main thread will do it. If not, the caller goes on
     */
    public static boolean hand(final Connection connection, @Nullable final Packet<?> packet, @Nullable final PacketSendListener listener, final boolean flush) {
        return Areas.isAsking() && handNow(connection, packet, listener, flush);
    }

    private static boolean handNow(final Connection connection, @Nullable final Packet<?> packet, @Nullable final PacketSendListener listener, final boolean flush) {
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
        if (here.ofAreaThread || !sending && here.area != null && here.area.team != null) { // no code of a plugin while a team runs
            QUEUE.add(new Sent(connection, packet, listener, flush));
            Lane.wakeMain();
            return true;
        }
        if (!sending) {
            send(Integer.MAX_VALUE);
        }
        return false;
    }

    /**
     * Main thread, when nobody waits for it.
     *
     * @return whether there was anything
     */
    static boolean send() {
        return QUEUE.peek() != null && send(AT_ONCE) != 0;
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
        sending = true;
        try {
            Lane.own(() -> {
                for (Sent sent; count[0] < most && (sent = QUEUE.poll()) != null; ++count[0]) {
                    if (sent.packet != null) {
                        sent.connection.send(sent.packet, sent.listener, sent.flush);
                    } else {
                        sent.connection.flushChannel();
                    }
                }
            });
        } finally {
            sending = false;
        }
        LaneStats.packets(count[0]);
        return count[0];
    }
}
