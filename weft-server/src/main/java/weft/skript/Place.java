package weft.skript;

import java.lang.invoke.VarHandle;
import java.lang.ref.WeakReference;
import java.util.Map;

/**
 * Where the value of a global variable is, or that it has none. The tree holds the entry as long as it is one of its own. After
 * a removal nothing may hold it any longer: its value can be a player who has left, or an entity of a world that is gone.
 */
public final class Place extends WeakReference<Map.Entry<String, Object>> {

    /** What {@link #now} gives if this is not the place any more. */
    public static final Object GONE = new Object();

    /** Where changes are counted that make this wrong. */
    public final Changes changes;
    private final boolean value;
    /** {@link Changes#removals}, or {@link Changes#additions} if there is no value. */
    private final int count;

    /** @param entry of the tree, null if there is no value */
    public Place(final Changes changes, final Map.Entry<String, Object> entry, final int count) {
        super(entry);
        this.changes = changes;
        this.value = entry != null;
        this.count = count;
    }

    /** The entry if this is still where the value is, else null. */
    public Map.Entry<String, Object> entry() {
        return this.value && this.count == this.changes.removals ? this.get() : null;
    }

    /**
     * The value, null for none, or {@link #GONE}. Needs no lock: a tree moves the content of its entries only when it loses
     * one, and that is counted before. Whatever another thread writes meanwhile could as well have come a moment later.
     */
    public Object now() {
        final Map.Entry<String, Object> entry = this.get();
        if (entry == null) {
            return this.none() ? null : GONE;
        }
        final Object found = entry.getValue();
        VarHandle.loadLoadFence();
        return this.count == this.changes.removals && !(found instanceof Map) ? found : GONE;
    }

    /** Whether there is still no value. */
    public boolean none() {
        return !this.value && this.count == this.changes.additions;
    }
}
