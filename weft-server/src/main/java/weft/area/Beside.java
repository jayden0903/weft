package weft.area;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import weft.Picture;
import weft.state.Shared;
import weft.state.TurnState;

/**
 * Pieces of the server thread's work for a crowded area that others do while it goes on with something else of the same area. It puts them down one after the other ({@link #add}), whoever has nothing
 * to do takes them in that order, and what is left when the server thread needs the result ({@link #finish}) it does itself. Nobody else puts anything down.
 *
 * <p>A piece only reads the world and writes what belongs to it. So before the server thread changes something that a piece reads it waits for that piece ({@link #finish(Predicate)}), or does it first if
 * nobody has begun with it. What a piece wants to send is sent by the server thread when all are done, in the order in which they were put down.</p>
 */
public abstract class Beside extends Work {

    /** Something that one thread does. */
    public abstract static class Piece {

        private static final int OPEN = 0;
        private static final int TAKEN = 1;
        private static final int DONE = 2;
        private static final java.lang.invoke.VarHandle STATE;

        static {
            try {
                STATE = java.lang.invoke.MethodHandles.lookup().findVarHandle(Piece.class, "state", int.class);
            } catch (final ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        private volatile int state;

        /** Any thread, once. */
        protected abstract void run(int slot);

        /** Whether another thread is doing something at this moment that this piece needs: then others come first. */
        protected boolean waits() {
            return false;
        }
    }

    /** So long a thread waits for the next piece. If a listener hangs in between it does not use up a core. */
    private static final long PATIENCE_NANOS = 2_000_000L;

    protected final Area area;
    private final int threads = Crew.teamSize();
    private volatile Piece[] pieces;
    private volatile int size;
    private final AtomicInteger next = new AtomicInteger();
    private final AtomicInteger inside = new AtomicInteger();
    private volatile boolean closed;
    @Nullable
    private volatile Throwable failure;

    // server thread
    private int finished;
    /** It is in a piece itself. */
    private boolean busy;
    private int handedOut;
    private boolean handsOut;

    protected Beside(final Area area, final int expected) {
        this.area = area;
        this.pieces = new Piece[Math.max(16, expected)];
    }

    // ---- the server thread

    protected final void add(final Piece piece) {
        final int size = this.size;
        Piece[] pieces = this.pieces;
        if (size == pieces.length) {
            this.pieces = pieces = Arrays.copyOf(pieces, size * 2);
        }
        pieces[size] = piece;
        this.size = size + 1; // whoever sees that sees the piece
    }

    /** How many were put down so far. */
    protected final int size() {
        return this.size;
    }

    protected final Piece piece(final int index) {
        return this.pieces[index];
    }

    /** No more pieces come: whoever finds none goes. */
    protected final void close() {
        this.closed = true;
    }

    protected final boolean isClosed() {
        return this.closed;
    }

    /** Any thread: whether there is a piece that nobody has taken. */
    final boolean hasPieces() {
        return this.next.get() < this.size && this.failure == null;
    }

    /** Everything that is there has been begun when this returns. More can come. */
    protected final void takePart() {
        if (!this.busy) {
            this.take(0, true);
        }
    }

    /** All pieces are done when this returns. More can come. */
    public final void finish() {
        final int size = this.size;
        if (this.busy) {
            return;
        }
        if (this.finished == size) {
            this.rethrow();
            return;
        }
        this.take(0, true);
        this.await(this.finished, size, null);
        this.finished = size;
        this.rethrow();
    }

    /** Whether the server thread is in a piece at this moment: then what comes after that one cannot be ready before it. */
    protected final boolean isBusy() {
        return this.busy;
    }

    /** Whether {@link #handOut} has something to do. */
    public final boolean hasUnsent() {
        return this.handedOut != this.size;
    }

    /**
     * Everything that was finished goes to its place in the order in which it was put down, each piece once. That can run a listener, and what this one does can lead back here: then the others still come
     * after the one that it was called for, as if they had not been made yet.
     */
    protected final void handOut(final Consumer<Piece> to) {
        if (this.handsOut) {
            return;
        }
        this.handsOut = true;
        try {
            while (this.handedOut != this.finished) {
                to.accept(this.pieces[this.handedOut++]);
            }
        } finally {
            this.handsOut = false;
        }
    }

    /** The same for some of them. */
    protected final void finish(final Predicate<Piece> which) {
        if (this.busy) {
            return;
        }
        while (this.finished < this.size && this.pieces[this.finished].state == Piece.DONE) { // it is asked again and again
            ++this.finished;
        }
        if (this.finished == this.size) {
            this.rethrow();
            return;
        }
        for (int i = this.finished; i < this.size; ++i) {
            final Piece piece = this.pieces[i];
            if (piece.state != Piece.DONE && which.test(piece) && this.claim(piece)) {
                this.run(piece, 0);
            }
        }
        this.await(this.finished, this.size, which);
        this.rethrow();
    }

    private void await(final int from, final int to, @Nullable final Predicate<Piece> which) {
        final long start = Picture.start();
        for (int i = from; i < to; ++i) {
            final Piece piece = this.pieces[i];
            if (which == null || piece.state != Piece.DONE && which.test(piece)) {
                while (piece.state != Piece.DONE) {
                    Thread.onSpinWait();
                }
            }
        }
        Picture.end(Picture.Piece.LAST, 4, start);
    }

    /** Everything was finished, and nobody is in here any more afterwards. */
    protected final void leave() {
        this.closed = true;
        while (this.inside.get() != 0) {
            Thread.onSpinWait();
        }
        Crew.over(this);
    }

    /** A piece has thrown something, and nobody begins with another one. */
    protected final boolean hasFailed() {
        return this.failure != null;
    }

    private void rethrow() {
        final Throwable failure = this.failure;
        if (failure != null) { // it stays: whoever waits for something that will never be there sees it
            throw Beside.<RuntimeException>unchecked(failure);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> T unchecked(final Throwable thrown) throws T {
        throw (T)thrown;
    }

    // ---- every thread

    @Override
    protected final void work() {
        final int slot = Crew.slot();
        if (slot >= this.threads) {
            return;
        }
        this.inside.getAndIncrement();
        try {
            if (this.closed && this.next.get() >= this.size) {
                return;
            }
            final Here here = Here.now();
            final TurnState state = TurnState.now();
            here.area = this.area;
            state.area = Shared.isShared() ? this.area.areaState() : null;
            try {
                this.take(slot, false);
            } finally {
                here.area = null;
                state.area = null;
            }
        } finally {
            this.inside.getAndDecrement();
        }
    }

    /** @param leaves whether to go when there is nothing at the moment, also if more can come */
    private void take(final int slot, final boolean leaves) {
        ArrayList<Piece> later = null;
        long waits = 0L;
        for (;;) {
            if (Crew.isAsideFor(slot)) {
                if (!weft.world.LoaderPass.isOn()) {
                    Crew.runAside();
                } else if (later == null || later.isEmpty()) {
                    return; // that takes longer than all of this, and the server thread waits until nobody is in here
                }
            }
            final boolean last = this.closed; // before the size: then nothing comes after it
            final int index = this.next.get();
            if (index < this.size) {
                waits = 0L;
                if (this.next.compareAndSet(index, index + 1)) {
                    final Piece piece = this.pieces[index];
                    if (!this.claim(piece)) {
                        continue;
                    }
                    if (this.waits(piece)) {
                        if (later == null) {
                            later = new ArrayList<>();
                        }
                        later.add(piece);
                    } else {
                        this.run(piece, slot);
                    }
                }
            } else if (later != null && !later.isEmpty()) {
                this.run(later.removeFirst(), slot);
            } else if (last || leaves) {
                return;
            } else if (Crew.hasBeside(this)) {
                return; // it comes back when there is something here again
            } else {
                final long now = System.nanoTime();
                if (waits == 0L) {
                    waits = now;
                } else if (now - waits > PATIENCE_NANOS) {
                    return;
                }
                for (int i = 0; i < 8; ++i) {
                    Thread.onSpinWait();
                }
            }
        }
    }

    private boolean waits(final Piece piece) {
        try {
            return piece.waits();
        } catch (final Throwable thrown) {
            this.failure = thrown;
            return false;
        }
    }

    private boolean claim(final Piece piece) {
        return Piece.STATE.compareAndSet(piece, Piece.OPEN, Piece.TAKEN);
    }

    private void run(final Piece piece, final int slot) {
        final boolean outer = this.busy;
        if (slot == 0) {
            this.busy = true;
        }
        final long start = Picture.start();
        try {
            if (this.failure == null) {
                piece.run(slot);
            }
        } catch (final Throwable thrown) {
            this.failure = thrown;
        } finally {
            if (slot == 0) {
                this.busy = outer;
            }
            piece.state = Piece.DONE;
            Picture.end(Picture.Piece.SENDS, slot, start);
        }
    }
}
