package weft.net;

import io.papermc.paper.event.packet.ClientTickEndEvent;
import java.util.concurrent.atomic.AtomicLong;
import weft.Switch;

/**
 * Every client says twenty times a second that its tick is over. All that Paper makes of it is that a player who has not
 * moved since the last time stands still. If no plugin listens, the network thread only counts these packets, and the
 * main thread catches up before it handles the next packet of the same player or when somebody asks how he moves.
 *
 * <p>One per {@link net.minecraft.server.network.ServerGamePacketListenerImpl}.</p>
 */
public final class ClientTicks {

    private static final Switch SWITCH = Switch.of("clientticks", true);

    /** High half: packets given to the main thread. Low half: client ticks that ended. In the order in which they arrive. */
    private final AtomicLong arrived = new AtomicLong();
    private int handled; // main thread: packets
    private int seen; // main thread: client ticks

    /** @return false if the packet has to be handled the normal way */
    public boolean count() {
        if (!SWITCH.on() || ClientTickEndEvent.getHandlerList().getRegisteredListeners().length != 0) {
            return false;
        }
        this.arrived.getAndIncrement();
        return true;
    }

    /** On the network thread: how many client ticks have ended before the packet that has just arrived. */
    public int before() {
        return (int) this.arrived.get();
    }

    /** That packet is on its way to the main thread. */
    public void sent() {
        this.arrived.getAndAdd(1L << 32);
    }

    /** Main thread: that packet has been handled. */
    public void handled() {
        ++this.handled;
    }

    /**
     * Main thread.
     *
     * @param ticks what {@link #before} returned for the packet that is handled next
     * @return how many client ticks have ended since the last call
     */
    public int until(final int ticks) {
        final int passed = ticks - this.seen;
        if (passed <= 0) {
            return 0;
        }
        this.seen = ticks;
        return passed;
    }

    /** Main thread, not while a packet is waiting that has arrived before the last client tick: the same as {@link #until} for a packet that would arrive now. */
    public int untilNow() {
        final long arrived = this.arrived.get();
        return this.handled - (int) (arrived >>> 32) >= 0 ? this.until((int) arrived) : 0;
    }
}
