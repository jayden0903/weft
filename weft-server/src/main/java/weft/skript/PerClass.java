package weft.skript;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;

/**
 * Remembers one value per class. What is remembered must not change afterwards, so a race only computes it twice.
 *
 * <p>Java keeps the values at the class they belong to. Classes of the server outlive a plugin, and an object of the plugin
 * there would keep the plugin's class loader, with everything in it, after a reload: see {@link #forgetAll()}.</p>
 */
public final class PerClass extends ClassValue<PerClass.Slot> {

    public static final class Slot {
        private static final VarHandle VALUE;

        static {
            try {
                VALUE = MethodHandles.lookup().findVarHandle(Slot.class, "value", Object.class);
            } catch (final ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        /** null: not known yet. Write objects that have more than final fields with {@link #publish}. */
        public Object value;

        /** For arrays and the like: whoever sees the object sees what is in it. */
        public void publish(final Object filled) {
            VALUE.setRelease(this, filled);
        }
    }

    /** All that have a slot. Also the lock for the lists of slots. */
    private static final List<PerClass> USED = new ArrayList<>();

    private final List<Slot> slots = new ArrayList<>();

    @Override
    protected Slot computeValue(final Class<?> type) {
        final Slot slot = new Slot();
        synchronized (USED) {
            if (this.slots.isEmpty()) {
                USED.add(this);
            }
            this.slots.add(slot);
        }
        return slot;
    }

    /** Nothing is known any more. */
    public void forget() {
        synchronized (USED) {
            for (final Slot slot : this.slots) {
                slot.value = null;
            }
        }
    }

    /** For a plugin that has just been loaded again: what the one before it has left. */
    public static void forgetAll() {
        synchronized (USED) {
            USED.forEach(PerClass::forget);
            USED.clear();
        }
    }
}
