package weft.kinds;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.function.BooleanSupplier;
import weft.Verify;
import weft.Weft;

/**
 * Something that a thread may work on ahead of the tick, while the server thread goes on with whatever comes between two ticks. Only one of them has it at a time.
 *
 * <p>Whoever works ahead only takes what is free, and never waits. Whoever has to change it because of what happens now waits until the other one is done with it: that is one player's part of the work and never more.</p>
 */
public abstract class Claim {

    /** Nobody works on it, and nothing was done ahead of the next tick. */
    public static final int FREE = 0;
    /** Somebody works ahead on it. */
    public static final int AHEAD = 1;
    /** That is done, the next tick finds it so. */
    public static final int DONE = 2;
    /** The thread that something happens to it on has it: nobody may work ahead on it. */
    public static final int HELD = 3;

    private static final VarHandle STATE;

    static {
        try {
            STATE = MethodHandles.lookup().findVarHandle(Claim.class, "weft$state", int.class);
        } catch (final ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @SuppressWarnings("FieldMayBeFinal")
    private volatile int weft$state = FREE;

    // ---- who works ahead

    /** Whether the calling thread may work on it now. Then {@link #weft$done} or {@link #weft$giveBack} has to follow, whatever happens. */
    public final boolean weft$tryAhead() {
        return this.weft$state == FREE && STATE.compareAndSet(this, FREE, AHEAD);
    }

    /** The end of {@link #weft$tryAhead}: the next tick finds it done. */
    public final void weft$done() {
        this.weft$state = DONE;
    }

    /** The end of {@link #weft$tryAhead}: nothing has changed. */
    public final void weft$giveBack() {
        this.weft$state = FREE;
    }

    // ---- who runs the player: the server thread, or the thread of his area

    public final boolean weft$isDone() {
        return this.weft$state == DONE;
    }

    /**
     * Before it is changed: from now on nobody works ahead on it. Waits for whoever does.
     *
     * @return what it was before. If that is {@link #HELD} somebody further up on the stack has it, and lets go of it himself; otherwise the caller has to, with {@link #weft$letGo}
     */
    public final int weft$hold() {
        while (true) {
            final int state = this.weft$state;
            if (state == AHEAD) {
                this.weft$await();
            } else if (state == HELD || STATE.compareAndSet(this, state, HELD)) {
                return state;
            }
        }
    }

    /** The same, but only if nothing was done ahead and nobody is at it. */
    public final boolean weft$tryHold() {
        return this.weft$state == FREE && STATE.compareAndSet(this, FREE, HELD);
    }

    public final void weft$letGo() {
        this.weft$state = FREE;
    }

    /**
     * In the tick, when nobody can work ahead any more: whether that was done for this tick. Afterwards it is free. That an exception has left it held is over then too.
     * If somebody is still at it something has gone wrong before, and this waits for him: two of them at once would be worse.
     */
    public final boolean weft$takeDone() {
        int state = this.weft$state;
        if (Weft.VERIFY) {
            final int found = state;
            Verify.check("kinds.land.over", found != AHEAD, () -> "somebody still works ahead in the tick");
        }
        while (state == AHEAD) {
            this.weft$await();
            state = this.weft$state;
        }
        if (state != FREE) {
            this.weft$state = FREE;
        }
        return state == DONE;
    }

    private void weft$await() {
        LandAhead.await(() -> this.weft$state != AHEAD);
    }

    /** Spins, and after a moment lets others have the processor: the one that is waited for may not have one. */
    static void spin(final BooleanSupplier isOver) {
        for (int i = 0; !isOver.getAsBoolean(); ++i) {
            if (i < 200) {
                Thread.onSpinWait();
            } else {
                Thread.yield();
            }
        }
    }
}
