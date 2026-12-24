package weft.state;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/**
 * How many changes of the entity lists of a level have begun and how many are over, and the same for the chunks that come and go. Written with the lock of the entity lookup, read by
 * everybody. An object of its own, because every search reads the fields of the lookup and none of these numbers.
 */
public final class Moves extends Padded {

    private static final VarHandle BEGUN;
    private static final VarHandle ENDED;
    private static final VarHandle CHUNKS_BEGUN;
    private static final VarHandle CHUNKS_ENDED;

    static {
        try {
            final MethodHandles.Lookup lookup = MethodHandles.lookup();
            BEGUN = lookup.findVarHandle(Moves.class, "begun", int.class);
            ENDED = lookup.findVarHandle(Moves.class, "ended", int.class);
            CHUNKS_BEGUN = lookup.findVarHandle(Moves.class, "chunksBegun", int.class);
            CHUNKS_ENDED = lookup.findVarHandle(Moves.class, "chunksEnded", int.class);
        } catch (final ReflectiveOperationException impossible) {
            throw new ExceptionInInitializerError(impossible);
        }
    }

    private int begun;
    private int ended;
    private int chunksBegun;
    private int chunksEnded;
    private long end01, end02, end03, end04, end05, end06, end07, end08, end09, end10, end11, end12, end13, end14, end15, end16;

    /** Only good if it is even and {@link #after} says the same. */
    public int before() {
        final int ended = (int)ENDED.getAcquire(this);
        return ended << 1 | ((int)BEGUN.getOpaque(this) == ended ? 0 : 1);
    }

    public int after() {
        VarHandle.loadLoadFence();
        return (int)BEGUN.getOpaque(this) << 1;
    }

    // with the lock. The caller sets the fences

    public void begin() {
        BEGUN.setOpaque(this, this.begun + 1);
    }

    public void end() {
        ENDED.setOpaque(this, this.ended + 1);
    }

    public void beginChunks() {
        CHUNKS_BEGUN.setOpaque(this, this.chunksBegun + 1);
    }

    public void endChunks() {
        CHUNKS_ENDED.setOpaque(this, this.chunksEnded + 1);
    }

    // for readers

    public int chunksEnded() {
        return (int)CHUNKS_ENDED.getAcquire(this);
    }

    public int chunksBegun() {
        return (int)CHUNKS_BEGUN.getOpaque(this);
    }
}
