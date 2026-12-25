package weft.net;

import io.netty.channel.Channel;
import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultChannelPromise;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.GenericFutureListener;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import javax.annotation.Nullable;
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

    /** See {@link Receipt}: a promise that nobody listens to finds out here what became of its packet, as soon as anybody asks. */
    private static final Switch RECEIPTS = Switch.of("packetpromise.receipts", true);
    private static final VarHandle RECEIPT;

    static {
        try {
            RECEIPT = MethodHandles.lookup().findVarHandle(PacketPromise.class, "receipt", Receipt.class);
        } catch (final ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @Nullable
    private Receipt receipt; // written on the event loop, read by everybody
    private boolean listened; // somebody has to be told. Another thread that sets it comes to the event loop afterwards

    public PacketPromise(final Channel channel) {
        super(channel);
    }

    // ---- the receipt

    /**
     * On the event loop: the packet is part of a piece for the socket now.
     *
     * @return false if this promise has to be told
     */
    boolean joins(final Receipt receipt) {
        final Receipt before = this.receipt;
        if (before != null && before != receipt) { // a handler has written two packets with one promise: the first one counts
            before.expect();
            return false;
        }
        if (!RECEIPTS.on()) {
            return false;
        }
        RECEIPT.setRelease(this, receipt);
        return !this.listened;
    }

    /** Any thread, before anybody hears something about this promise. */
    private void look() {
        final Receipt receipt = (Receipt) RECEIPT.getAcquire(this);
        if (receipt != null && receipt.isDone() && !super.isDone()) {
            this.settle(receipt);
        }
    }

    private void settle(final Receipt receipt) {
        final Throwable cause = receipt.cause();
        if (cause == null) {
            super.trySuccess(null);
        } else if (super.tryFailure(cause)) {
            this.fire();
        }
    }

    /** Any thread: somebody wants to be told. */
    private void listen() {
        this.listened = true;
        final EventExecutor executor = this.executor();
        if (executor.inEventLoop()) {
            this.expect();
        } else {
            try {
                executor.execute(this::expect);
            } catch (final RejectedExecutionException e) { // the thread has ended, nothing changes any more
                this.look();
            }
        }
    }

    private void expect() {
        final Receipt receipt = this.receipt;
        if (receipt != null) {
            if (receipt.isDone()) {
                this.look();
            } else {
                receipt.expect();
            }
        }
    }

    @Override
    public boolean isDone() {
        if (super.isDone()) {
            return true;
        }
        this.look();
        return super.isDone();
    }

    @Override
    public boolean isSuccess() {
        this.look();
        return super.isSuccess();
    }

    @Override
    public Throwable cause() {
        this.look();
        return super.cause();
    }

    @Override
    public Void getNow() {
        this.look();
        return super.getNow();
    }

    @Override
    public boolean isCancellable() {
        this.look();
        return super.isCancellable();
    }

    @Override
    public boolean isCancelled() {
        this.look();
        return super.isCancelled();
    }

    @Override
    public boolean setUncancellable() {
        this.look();
        return super.setUncancellable();
    }

    @Override
    public boolean trySuccess(final Void result) {
        this.look();
        return super.trySuccess(result);
    }

    @Override
    public ChannelPromise setSuccess(final Void result) {
        this.look();
        return super.setSuccess(result);
    }

    @Override
    public ChannelPromise await() throws InterruptedException {
        this.listen();
        return super.await();
    }

    @Override
    public ChannelPromise awaitUninterruptibly() {
        this.listen();
        return super.awaitUninterruptibly();
    }

    @Override
    public boolean await(final long time, final TimeUnit unit) throws InterruptedException {
        this.listen();
        return super.await(time, unit);
    }

    @Override
    public boolean await(final long millis) throws InterruptedException {
        this.listen();
        return super.await(millis);
    }

    @Override
    public boolean awaitUninterruptibly(final long time, final TimeUnit unit) {
        this.listen();
        return super.awaitUninterruptibly(time, unit);
    }

    @Override
    public boolean awaitUninterruptibly(final long millis) {
        this.listen();
        return super.awaitUninterruptibly(millis);
    }

    @Override
    public String toString() {
        this.look();
        return super.toString();
    }

    // ---- the exception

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
        super.addListener(listener);
        this.listen();
        return this;
    }

    @Override
    @SafeVarargs
    public final ChannelPromise addListeners(final GenericFutureListener<? extends Future<? super Void>>... listeners) {
        this.heard = true;
        super.addListeners(listeners);
        this.listen();
        return this;
    }

    private void fire() {
        if (this.armed && !this.isSuccess() && FIRED.compareAndSet(this, 0, 1)) {
            this.channel().pipeline().fireExceptionCaught(this.cause());
        }
    }

    @Override
    public boolean tryFailure(final Throwable cause) {
        this.look();
        final boolean result = super.tryFailure(cause);
        if (result) {
            this.fire();
        }
        return result;
    }

    @Override
    public ChannelPromise setFailure(final Throwable cause) {
        this.look();
        super.setFailure(cause);
        this.fire();
        return this;
    }

    @Override
    public boolean cancel(final boolean mayInterruptIfRunning) {
        this.look();
        final boolean result = super.cancel(mayInterruptIfRunning);
        if (result) {
            this.fire();
        }
        return result;
    }
}
