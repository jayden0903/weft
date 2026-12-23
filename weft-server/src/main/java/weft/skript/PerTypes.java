package weft.skript;

/**
 * Remembers one value per class and two more things, compared by identity. Meant for few combinations per class; the
 * rest is not remembered.
 */
public final class PerTypes {

    /** What to remember where the answer is "nothing". */
    public static final Object NOTHING = new Object();
    private static final int MOST = 24;

    private final PerClass byClass = new PerClass();

    /** null: not known. */
    public Object get(final Class<?> type, final Object second, final Object third) {
        final Object[] known = (Object[]) this.byClass.get(type).value;
        if (known != null) {
            for (int i = 0; i < known.length; i += 3) {
                if (known[i] == second && known[i + 1] == third) {
                    return known[i + 2];
                }
            }
        }
        return null;
    }

    /** @param value null stands for {@link #NOTHING} */
    public synchronized void put(final Class<?> type, final Object second, final Object third, final Object value) {
        final PerClass.Slot slot = this.byClass.get(type);
        final Object[] known = (Object[]) slot.value;
        final int length = known == null ? 0 : known.length;
        if (length >= MOST * 3) {
            return;
        }
        final Object[] more = new Object[length + 3];
        if (known != null) {
            System.arraycopy(known, 0, more, 0, length);
        }
        more[length] = second;
        more[length + 1] = third;
        more[length + 2] = value == null ? NOTHING : value;
        slot.publish(more);
    }
}
