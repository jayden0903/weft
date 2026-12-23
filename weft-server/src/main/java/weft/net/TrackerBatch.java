package weft.net;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.network.Connection;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.network.ServerPlayerConnection;
import weft.Switch;
import weft.Weft;
import weft.area.Here;

/**
 * The packets that the entity tracker sends to one player, handed to the event loop as one task and written as one
 * buffer. Each packet is encoded once for all its viewers. A player gets the same bytes in the same order as before.
 *
 * <p>A batch is only open while the server's own code runs. It is handed over before the same player gets any other
 * packet ({@link Connection#send}), and before code of a plugin runs ({@link #interrupt}), which might write to the
 * channel directly.</p>
 */
public final class TrackerBatch implements Runnable {

    public static final Switch SWITCH = Switch.of("sharedframes", true);

    private static final int MAX_PACKETS = 64;
    private static final int LARGEST_LENGTH = (1 << 21) - 1; // what fits into the three bytes of the length

    /** What a thread collects. Only the one that runs the area of a player puts packets for him into a batch. */
    public static final class Open {
        private final List<TrackerBatch> batches = new ArrayList<>(); // and some that have been handed over already
        private boolean collecting;
    }

    private final Connection connection;
    private final SharedPacket[] packets = new SharedPacket[MAX_PACKETS];
    private final int[] numbers = Weft.VERIFY ? new int[MAX_PACKETS] : null;
    private int size;

    private TrackerBatch(final Connection connection) {
        this.connection = connection;
    }

    /** The tracker starts with the next entity, and no code of a plugin runs before {@link #interrupt} is called. */
    public static void collect() {
        Here.now().trackerBatches.collecting = SWITCH.on();
    }

    /** The tracker is done. */
    public static void finish() {
        interrupt();
    }

    /** Code of a plugin is about to run. Until the next entity, every packet is sent on its own. */
    public static void interrupt() {
        final Here here = Here.orNull();
        if (here != null && here.trackerBatches.collecting) {
            final Open open = here.trackerBatches;
            open.collecting = false;
            for (final TrackerBatch batch : open.batches) {
                batch.submit(false);
            }
            open.batches.clear();
        }
    }

    /** @return false if the caller has to send the packet */
    public static boolean broadcast(final Packet<?> packet, final Set<ServerPlayerConnection> viewers) {
        final Here here = Here.orNull();
        if (here == null || !here.trackerBatches.collecting || viewers.isEmpty() || !SharedPacket.isShareable(packet)) {
            return false;
        }
        final SharedPacket shared = new SharedPacket(packet);
        if (viewers instanceof final SeenBySet set) {
            set.offer(shared);
        } else {
            for (final ServerPlayerConnection viewer : viewers) {
                offer(viewer, shared);
            }
        }
        return true;
    }

    static void offer(final ServerPlayerConnection viewer, final SharedPacket packet) {
        if (!add(viewer, packet)) {
            viewer.send(packet.packet);
        }
    }

    private static boolean add(final ServerPlayerConnection viewer, final SharedPacket packet) {
        if (viewer.getClass() != ServerGamePacketListenerImpl.class) {
            return false;
        }
        final ServerGamePacketListenerImpl listener = (ServerGamePacketListenerImpl) viewer;
        final Connection connection = listener.connection;
        if (!Here.owns(listener.player) || !listener.weft$sendsWithoutFlush() || !connection.weft$sendsAtOnce()) {
            return false;
        }
        TrackerBatch batch = connection.weft$batch;
        if (batch == null) {
            if (!StockPipeline.isServerConnection(connection) || !StockPipeline.isStockChannel(connection.channel)) {
                return false;
            }
            connection.weft$batch = batch = new TrackerBatch(connection);
            Here.now().trackerBatches.batches.add(batch);
        }
        if (Weft.VERIFY) {
            batch.numbers[batch.size] = connection.weft$lazySend.number();
        }
        batch.packets[batch.size++] = packet;
        if (batch.size == MAX_PACKETS) {
            batch.submit(true); // enough work for the network thread to start on
        }
        return true;
    }

    /** Hands the packets over. Everything that is sent to this player from now on comes after them. */
    public void submit(final boolean wake) {
        if (this.connection.weft$batch == this) {
            this.connection.weft$batch = null;
            this.connection.weft$submit(this, this.size, wake);
        }
    }

    /** On the event loop. */
    @Override
    public void run() {
        if (Weft.VERIFY) {
            for (int i = 0; i < this.size; ++i) {
                this.connection.weft$lazySend.written(this.numbers[i]);
            }
        }
        if (!this.connection.isConnected()) {
            return;
        }
        final Channel channel = this.connection.channel;
        final StockPipeline pipeline = StockPipeline.inspect(this.connection, channel);
        final int threshold = pipeline == null ? 0 : pipeline.threshold();
        final WriteCollector collector = pipeline != null && pipeline.collector().begin(pipeline.prepender()) ? pipeline.collector() : null;
        ByteBuf out = null;
        for (int i = 0; i < this.size; ++i) {
            final SharedPacket shared = this.packets[i];
            final byte[] body = pipeline == null ? null : shared.body(channel, pipeline.encoder());
            if (body == null || body.length >= (threshold < 0 ? LARGEST_LENGTH : threshold)) {
                write(pipeline, out);
                out = null;
                this.connection.weft$write(channel, shared.packet);
                continue;
            }
            if (Weft.VERIFY) {
                shared.verify(channel, pipeline.encoder());
            }
            if (collector != null) {
                collector.writeBody(pipeline.prepender(), body, threshold);
                continue;
            }
            if (out == null) {
                out = channel.alloc().directBuffer((this.size - i) * 24);
            }
            // what the prepender and, for a packet that is too small to be compressed, the compressor add
            if (threshold < 0) {
                VarInt.write(out, body.length);
            } else {
                VarInt.write(out, body.length + 1);
                out.writeByte(0);
            }
            out.writeBytes(body);
        }
        write(pipeline, out);
    }

    private static void write(final StockPipeline pipeline, @Nullable final ByteBuf out) {
        if (out != null) {
            pipeline.prepender().write(out).addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE);
        }
    }
}
