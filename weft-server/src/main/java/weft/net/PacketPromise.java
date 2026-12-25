package weft.net;

import io.netty.channel.Channel;
import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultChannelPromise;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.GenericFutureListener;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import weft.Switch;

/**
 * The promise of one packet that tells the pipeline about a failure by itself, as
 * {@link io.netty.channel.ChannelFutureListener#FIRE_EXCEPTION_ON_FAILURE} does. A listener for every packet costs more than
 * encoding a small one. For everybody else it is a promise like any other.
 */
public final class PacketPromise extends DefaultChannelPromise {

    public static final Switch SWITCH = Switch.of("packetpromise", true);
    /** See {@link #expectBookkeeping}. */
    private static final Switch BOOKS = Switch.of("packetpromise.books", true);

    private static final AtomicIntegerFieldUpdater<PacketPromise> FIRED = AtomicIntegerFieldUpdater.newUpdater(PacketPromise.class, "fired");
    private volatile int fired;
    private volatile boolean armed;
    private volatile boolean heard;
    private boolean keepsBooks; // event loop only

    public PacketPromise(final Channel channel) {
        super(channel);
    }

    /** At the point where the listener would be added. */
    public void fireExceptionOnFailure() {
        this.armed = true;
        if (this.isDone()) {
            this.fire();
        }
    }

    /**
     * Event loop: whether the next listener is one that a handler adds to every packet, only to tidy up after itself. It is told as always, but that is no reason to
     * flush: nothing is sent then. The listeners after that one count as usual.
     */
    public void expectBookkeeping(final boolean next) {
        this.keepsBooks = next && BOOKS.on();
    }

    private void hear() {
        if (this.keepsBooks) {
            this.keepsBooks = false;
        } else {
            this.heard = true;
        }
    }

    /** Whether somebody wants to know when the packet has been written, which is not before the next flush. */
    public boolean isHeard() {
        return this.heard;
    }

    @Override
    public ChannelPromise addListener(final GenericFutureListener<? extends Future<? super Void>> listener) {
        this.hear();
        return super.addListener(listener);
    }

    @Override
    @SafeVarargs
    public final ChannelPromise addListeners(final GenericFutureListener<? extends Future<? super Void>>... listeners) {
        this.heard = true;
        return super.addListeners(listeners);
    }

    private void fire() {
        if (this.armed && !this.isSuccess() && FIRED.compareAndSet(this, 0, 1)) {
            this.channel().pipeline().fireExceptionCaught(this.cause());
        }
    }

    @Override
    public boolean tryFailure(final Throwable cause) {
        final boolean result = super.tryFailure(cause);
        if (result) {
            this.fire();
        }
        return result;
    }

    @Override
    public ChannelPromise setFailure(final Throwable cause) {
        super.setFailure(cause);
        this.fire();
        return this;
    }

    @Override
    public boolean cancel(final boolean mayInterruptIfRunning) {
        final boolean result = super.cancel(mayInterruptIfRunning);
        if (result) {
            this.fire();
        }
        return result;
    }
}
