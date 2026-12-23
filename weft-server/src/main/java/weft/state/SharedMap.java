package weft.state;

import java.lang.invoke.VarHandle;
import java.util.function.BiConsumer;
import javax.annotation.Nullable;

/**
 * A map by identity that any thread may read without a lock while one thread adds to it. It has no way to take an entry out.
 *
 * <p>Those who add have to take turns, for example with a lock. An entry that another thread adds at the same time is found or not. One that is found is
 * complete, with everything that was written into the value before {@link #put}. For the reader it is the same work as a usual hash map.</p>
 */
public final class SharedMap<K, V> {

    /** Key and value side by side. Half of it stays empty, so every search ends. */
    private Object[] table = new Object[8];
    private int size;

    @Nullable
    @SuppressWarnings("unchecked")
    public V get(final K key) {
        final Object[] table = this.table;
        final int mask = table.length - 2;
        for (int i = start(key) & mask; ; i = i + 2 & mask) {
            final Object other = table[i];
            if (other == key) {
                return (V)table[i + 1];
            }
            if (other == null) {
                return null;
            }
        }
    }

    /** The key must not be there yet. */
    public void put(final K key, final V value) {
        if (4 * ++this.size > this.table.length) {
            final Object[] old = this.table;
            final Object[] larger = new Object[2 * old.length];
            for (int i = 0; i < old.length; i += 2) {
                if (old[i] != null) {
                    insert(larger, old[i], old[i + 1]);
                }
            }
            insert(larger, key, value);
            VarHandle.releaseFence(); // the reader follows the reference, that is enough on its side
            this.table = larger;
            return;
        }
        insert(this.table, key, value);
    }

    private static void insert(final Object[] table, final Object key, final Object value) {
        final int mask = table.length - 2;
        int i = start(key) & mask;
        while (table[i] != null) {
            i = i + 2 & mask;
        }
        table[i + 1] = value;
        VarHandle.releaseFence(); // whoever sees the key sees the value, see get
        table[i] = key;
    }

    private static int start(final Object key) {
        return System.identityHashCode(key) * 0x9E3779B1 >>> 15;
    }

    public int size() {
        return this.size;
    }

    /** Only for the thread that may add. */
    @SuppressWarnings("unchecked")
    public void forEach(final BiConsumer<? super K, ? super V> action) {
        final Object[] table = this.table;
        for (int i = 0; i < table.length; i += 2) {
            if (table[i] != null) {
                action.accept((K)table[i], (V)table[i + 1]);
            }
        }
    }

    /** Keys at even places, their values behind them, null where nothing is. Only for the thread that may add, and not to be written. */
    public Object[] raw() {
        return this.table;
    }
}
