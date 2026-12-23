package weft.state;

import java.util.HashSet;
import java.util.Set;

/**
 * A {@link HashSet} whose copy is iterated in the same order. The order follows from the size of the table, which a usual copy chooses by what
 * the set contains now, and a table never shrinks. Which of two equally good points of interest a villager takes depends on it.
 */
public final class RecordSet<E> extends HashSet<E> {

    private int most; // elements at a time

    public RecordSet() {
    }

    private RecordSet(final RecordSet<E> from) {
        super(room(from.most));
        this.most = from.most;
        for (final E element : from) {
            super.add(element);
        }
    }

    /** Of a table that has begun with 16 and has been doubled whenever it was three quarters full. */
    public static int room(final int most) {
        int room = 16;
        while (most > room - (room >> 2)) {
            room <<= 1;
        }
        return room;
    }

    @Override
    public boolean add(final E element) {
        final boolean added = super.add(element);
        this.most = Math.max(this.most, this.size());
        return added;
    }

    public RecordSet<E> copy() {
        return new RecordSet<>(this);
    }

    /** For sets of any kind. */
    public static <E> Set<E> copy(final Set<E> set) {
        return set instanceof final RecordSet<E> own ? own.copy() : new HashSet<>(set);
    }
}
