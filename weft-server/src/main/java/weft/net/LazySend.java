package weft.net;

import io.netty.channel.Channel;
import io.netty.channel.EventLoop;
import io.netty.util.concurrent.SingleThreadEventExecutor;
import io.papermc.paper.util.MCUtil;
import javax.annotation.Nullable;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import weft.Switch;
import weft.Verify;

/**
 * Hands packets that are not flushed yet to the event loop without waking it up. During a tick the server suspends
 * flushing, so nothing sent then can reach the socket before the flush at the end of the tick, and that flush does wake
 * the loop. Waking it for every packet costs the main thread about a microsecond each time.
 *
 * <p>One per {@link net.minecraft.network.Connection}. The tasks, their queue and their order stay the same.</p>
 */
public final class LazySend {

    public static final Switch SWITCH = Switch.of("lazysend", true);

    /**
     * After this many packets the loop is woken up anyway: with many viewers a tick produces thousands of packets, and
     * the network threads should encode them while the tick is still running.
     */
    private static final int WAKE_EVERY = 48;

    // Only the main thread sends without flushing, so only the main thread uses these.
    private Channel channel;
    private SingleThreadEventExecutor loop; // null if the channel is not Netty's own
    private int sinceWake;

    // verify only
    private int sent; // main thread
    private int written; // event loop

    /**
     * Runs the task on the event loop, after everything that was handed over before.
     *
     * @param packet what the task writes, null for a batch of small packets
     * @param wake   whether the loop has to start on it now
     */
    public void execute(final Channel channel, @Nullable final Packet<?> packet, final boolean wake, final Runnable task) {
        if (weft.Weft.VERIFY && task instanceof final Ordered ordered && !StockPipeline.isStockChannel(channel)) {
            // ProtocolLib finds the packet in the fields of the task: with a check around it the plugin would not hear the packet
            --this.sent;
            if (weft.lane.PluginCount.ON) weft.lane.PluginCount.hand(channel, ordered.task); else // Weft - lane - count what plugins do
            channel.eventLoop().execute(ordered.task);
            return;
        }
        if (wake || !SWITCH.on() || !MCUtil.isMainThread() || !this.mayDelay(channel, packet)) {
            if (weft.lane.PluginCount.ON) weft.lane.PluginCount.hand(channel, task); else // Weft - lane - count what plugins do
            channel.eventLoop().execute(task);
        } else {
            this.loop.lazyExecute(task);
        }
    }

    /**
     * Main thread: hands over a flush.
     *
     * @return the event loop if it has to be woken up
     */
    @Nullable
    public EventLoop flush(final Channel channel, final Runnable flush) {
        final Runnable task = weft.Weft.VERIFY ? this.verifyFlush(flush) : flush;
        if (!SWITCH.on() || !this.isLazy(channel)) {
            channel.eventLoop().execute(task);
            return null;
        }
        this.loop.lazyExecute(task);
        return (EventLoop) this.loop;
    }

    private boolean isLazy(final Channel channel) {
        if (channel != this.channel) {
            this.loop = StockPipeline.isStockChannel(channel) ? (SingleThreadEventExecutor) channel.eventLoop() : null;
            this.channel = channel;
        }
        return this.loop != null;
    }

    private boolean mayDelay(final Channel channel, @Nullable final Packet<?> packet) {
        final boolean lazy = this.isLazy(channel);
        // Chunks are expensive to encode and compress, start on them at once.
        if (++this.sinceWake >= WAKE_EVERY || packet instanceof ClientboundLevelChunkWithLightPacket) {
            this.sinceWake = 0;
            return false;
        }
        return lazy;
    }

    /** Verify mode, main thread: the number of the packet that is being sent. */
    int number() {
        return ++this.sent;
    }

    /** Verify mode, event loop: this packet is written now, which must happen in the order in which they were sent. */
    void written(final int number) {
        ++this.written;
        Verify.check("lazysend.order", this.written == number, () -> "packet " + number + " is written as number " + this.written);
    }

    /** Verify mode: the task that writes a packet, with a check of the order if the main thread sends it. */
    public Runnable verifyOrder(final Runnable task) {
        if (!MCUtil.isMainThread()) {
            return task;
        }
        return new Ordered(this, this.number(), task);
    }

    private record Ordered(LazySend sender, int number, Runnable task) implements Runnable {
        @Override
        public void run() {
            this.sender.written(this.number);
            this.task.run();
        }
    }

    /** Verify mode, main thread: a flush must find every packet sent before it already written. */
    public Runnable verifyFlush(final Runnable flush) {
        final int expected = this.sent;
        return () -> {
            Verify.check("lazysend.flush", this.written - expected >= 0, () -> (expected - this.written) + " packets missing at the flush");
            flush.run();
        };
    }
}
