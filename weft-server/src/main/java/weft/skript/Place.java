package weft.skript;

import java.lang.ref.WeakReference;
import java.util.Map;

/**
 * Where the value of a global variable is, or that it has none. The tree holds the entry as long as it is one of its own. After
 * a removal nothing may hold it any longer: its value can be a player who has left, or an entity of a world that is gone.
 */
public final class Place extends WeakReference<Map.Entry<String, Object>> {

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

    /** Whether there is still no value. */
    public boolean none() {
        return !this.value && this.count == this.changes.additions;
    }
}
