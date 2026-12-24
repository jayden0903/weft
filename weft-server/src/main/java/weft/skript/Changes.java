package weft.skript;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/**
 * How often something changed below one first part of the names, like "mana" in <code>{mana::%uuid of player%}</code>.
 * Written while the lock for changing global variables is held, read while the one for reading them is held.
 */
public final class Changes {

    /** First parts that are counted at once. A name with a new one is looked up in the plain way when there are so many. */
    public static final int MOST = 4096;

    /** Changes wait for the lock. The next one makes them, so nobody may leave out one that would do nothing itself. */
    public static volatile boolean waiting;

    /** Goes up whenever an entry of the trees may have become a dead one: after a removal, and when a value becomes a list. */
    public int removals;
    /** Goes up whenever a variable is there that was not there before. */
    public int additions;
    /** Nobody counts here any longer. */
    public boolean over;

    public static final int STRIPES = 64;

    private static final VarHandle WRITES;
    private static final VarHandle SOME = MethodHandles.arrayElementVarHandle(int[].class);

    static {
        try {
            WRITES = MethodHandles.lookup().findVarHandle(Changes.class, "writes", int.class);
        } catch (final ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Goes up after every write, on whatever thread, and when a change is queued. Asked without a lock. */
    @SuppressWarnings("unused")
    private int writes;
    /** The same for some of the variables each, by the second part of the name. */
    private final int[] some = new int[STRIPES];

    /** Whoever reads this and then a value, and gets the same number later, knows that the value is still the same. */
    public int writes() {
        return (int) WRITES.getAcquire(this);
    }

    public int writes(final int stripe) {
        return (int) SOME.getAcquire(this.some, stripe);
    }

    /** @param stripe of the variable, below zero if any of them may be another one now */
    public void wrote(final int stripe) {
        if (stripe >= 0) {
            SOME.getAndAddRelease(this.some, stripe, 1);
        } else {
            for (int i = 0; i < STRIPES; ++i) {
                SOME.getAndAddRelease(this.some, i, 1);
            }
        }
        // last: who finds the same number here does not look further
        WRITES.getAndAddRelease(this, 1);
    }

    /** Of a variable with these parts, or of what is below them; below zero for a whole list. */
    public static int stripe(final String[] parts) {
        if (parts.length == 0 || parts.length > 1 && parts[1].equals("*")) {
            return -1;
        }
        final int hash = parts[parts.length == 1 ? 0 : 1].hashCode();
        return (hash ^ hash >>> 6 ^ hash >>> 16) & STRIPES - 1;
    }

    /** Before and after an entry goes: who reads one without a lock looks at the number after it. */
    public void removed() {
        ++this.removals;
        VarHandle.storeStoreFence();
    }

    public void end() {
        ++this.removals;
        ++this.additions;
        this.over = true;
        this.wrote(-1);
    }
}
