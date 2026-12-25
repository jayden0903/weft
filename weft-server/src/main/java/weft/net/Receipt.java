package weft.net;

import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelPromise;
import java.util.Arrays;
import javax.annotation.Nullable;

/**
 * What became of packets that go to the socket as one piece. Each of them has a promise of its own, as handlers of plugins expect, but nobody listens to nearly all of them: such a
 * {@link PacketPromise} is not told, it looks here when it is asked. Written on the event loop only.
 */
final class Receipt implements ChannelFutureListener {

    private ChannelPromise[] promises;
    private int count;
    private boolean expected; // somebody waits for one of them
    @Nullable
    private Throwable cause;
    private volatile boolean done; // after the cause

    Receipt(final int usual) {
        this.promises = new ChannelPromise[Math.max(8, usual)];
    }

    void add(final ChannelPromise promise) {
        if (this.count == this.promises.length) {
            this.promises = Arrays.copyOf(this.promises, this.count << 1);
        }
        this.promises[this.count++] = promise;
        if (!(promise instanceof final PacketPromise own) || !own.joins(this)) {
            this.expected = true;
        }
    }

    int count() {
        return this.count;
    }

    /** On the event loop: one of them has to be told. */
    void expect() {
        this.expected = true;
    }

    /** Any thread. */
    boolean isDone() {
        return this.done;
    }

    /** After {@link #isDone}. Null: it has been written. */
    @Nullable
    Throwable cause() {
        return this.cause;
    }

    @Override
    public void operationComplete(final ChannelFuture written) {
        final ChannelPromise[] promises = this.promises;
        final Throwable cause = written.isSuccess() ? null : written.cause();
        this.promises = null;
        this.cause = cause;
        this.done = true;
        if (cause == null && !this.expected) {
            return;
        }
        for (int i = 0; i < this.count; ++i) {
            if (cause == null) {
                promises[i].trySuccess();
            } else {
                promises[i].tryFailure(cause);
            }
        }
    }
}
