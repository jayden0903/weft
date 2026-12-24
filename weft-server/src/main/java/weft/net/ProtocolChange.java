package weft.net;

import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.ReportedException;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import weft.Switch;

/**
 * What the server thread has to do once the network thread has changed the protocol of a connection, in both directions.
 *
 * <p>Paper's server thread sleeps until that is done, four times for each player who logs in. The change stands at the end of
 * the queue of a network thread that serves many players, and when it has more to do than it can, that queue is seconds
 * long: one player who comes back stops the whole server for as long.</p>
 *
 * <p>Here the rest of the work comes as a task when the change is done. For the player it is as if the packet that asked for
 * the change had arrived so much later. Nothing that the client sends after that packet overtakes it: the network thread
 * hands the task over before it reads again. The change itself must not turn reading on as Paper's does: what came in one
 * piece with the packet already lies in front of the decoder and is handled within that call.</p>
 */
public final class ProtocolChange implements ChannelFutureListener {

    public static final Switch NO_WAIT = Switch.of("join.noWait", true);

    private final MinecraftServer server;
    private final ServerConfigurationPacketListenerImpl listener;
    private final Packet<?> packet;
    private final Runnable rest;
    private final boolean listens;
    private final AtomicInteger left = new AtomicInteger(2);
    private final ChannelFuture[] changes = new ChannelFuture[2];

    /**
     * To be told about both changes, that is, given to each of them before it is written. Server thread only.
     *
     * @param listener of the configuration phase, gets no keep alive packets until then, as the client does not read them
     * @param packet   the one that asked for the change, for error messages
     * @param rest     what follows, on the server thread; not if the player has gone by then
     * @param listens  whether the listener takes what the client sends next, so that it can be read as soon as the rest is on its way.
     *                 Otherwise the rest brings another listener, and that turns reading on
     */
    public ProtocolChange(final MinecraftServer server, final ServerConfigurationPacketListenerImpl listener, final Packet<?> packet, final Runnable rest, final boolean listens) {
        this.server = server;
        this.listener = listener;
        this.packet = packet;
        this.rest = rest;
        this.listens = listens;
        listener.weft$waitingToJoin = true;
    }

    @Override
    public void operationComplete(final ChannelFuture change) {
        final int left = this.left.decrementAndGet();
        synchronized (this.changes) {
            this.changes[left] = change;
        }
        if (left != 0) {
            return;
        }
        try {
            this.server.executeIfPossible(() -> {
                this.listener.weft$waitingToJoin = false;
                handle(this.listener, this.packet, () -> {
                    synchronized (this.changes) {
                        // nothing to wait for, this only says if it went wrong
                        Connection.weft$await(this.changes[1]);
                        Connection.weft$await(this.changes[0]);
                    }
                    this.rest.run();
                });
            });
        } catch (final RejectedExecutionException stopping) {
            return; // the server closes all connections
        }
        if (this.listens && this.changes[0].isSuccess() && this.changes[1].isSuccess()) {
            change.channel().config().setAutoRead(true);
        }
    }

    /** What {@link PacketUtils#ensureRunningOnSameThread} does around the handler of a packet. */
    static void handle(final PacketListener listener, final Packet<?> packet, final Runnable handler) {
        PacketUtils.packetProcessing.push(listener);
        try {
            if (listener instanceof final ServerCommonPacketListenerImpl common && common.processedDisconnect || !listener.shouldHandleMessage(packet)) {
                return;
            }
            handler.run();
        } catch (final Exception exception) {
            if (exception instanceof ReportedException reported && reported.getCause() instanceof OutOfMemoryError) {
                throw makeReported(exception, packet, listener);
            }
            listener.onPacketError(packet, exception);
        } finally {
            PacketUtils.packetProcessing.pop();
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ReportedException makeReported(final Exception exception, final Packet<?> packet, final PacketListener listener) {
        return PacketUtils.makeReportedException(exception, (Packet) packet, listener);
    }
}
