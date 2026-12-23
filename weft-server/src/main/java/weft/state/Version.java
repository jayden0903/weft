package weft.state;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/**
 * The number of a table that is read without a lock. Its writers, who take turns, call {@link #begin} and {@link #end}. A reader asks for {@link #before}, reads, and
 * may use what it has read if {@link #still} says that nobody wrote meanwhile. Until then it may have seen anything, so its loops need a bound.
 */
public final class Version {

    private static final VarHandle BEGUN;
    private static final VarHandle ENDED;

    static {
        try {
            BEGUN = MethodHandles.lookup().findVarHandle(Version.class, "begun", int.class);
            ENDED = MethodHandles.lookup().findVarHandle(Version.class, "ended", int.class);
        } catch (final ReflectiveOperationException impossible) {
            throw new ExceptionInInitializerError(impossible);
        }
    }

    private int begun;
    private int ended;

    public void begin() {
        BEGUN.setOpaque(this, this.begun + 1);
        VarHandle.storeStoreFence();
    }

    /** Has to follow in every case, or readers wait forever. */
    public void end() {
        ENDED.setRelease(this, this.begun);
    }

    public int before() {
        return (int)ENDED.getAcquire(this);
    }

    public boolean still(final int before) {
        VarHandle.acquireFence();
        return (int)BEGUN.getOpaque(this) == before;
    }
}
