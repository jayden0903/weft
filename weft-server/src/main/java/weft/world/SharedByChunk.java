package weft.world;

import ca.spottedleaf.concurrentutil.map.ConcurrentLong2ReferenceChainedHashTable;
import it.unimi.dsi.fastutil.longs.AbstractLong2ObjectMap;
import it.unimi.dsi.fastutil.objects.AbstractObjectSet;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import it.unimi.dsi.fastutil.objects.ObjectSet;
import java.util.Iterator;
import org.jspecify.annotations.Nullable;

/**
 * Something for each chunk of a level that all its areas look up. A chunk that comes or goes has its turn while the areas far from it run, and they must not see a map that is just growing: so any
 * thread may read this one while another writes. What belongs to a chunk is still only for whoever has its area.
 */
public final class SharedByChunk<V> extends AbstractLong2ObjectMap<V> {

    private final ConcurrentLong2ReferenceChainedHashTable<V> table = new ConcurrentLong2ReferenceChainedHashTable<>();

    @Override
    @Nullable
    public V get(final long chunk) {
        return this.table.get(chunk);
    }

    @Override
    public boolean containsKey(final long chunk) {
        return this.table.containsKey(chunk);
    }

    @Override
    @Nullable
    public V put(final long chunk, final V value) {
        return this.table.put(chunk, value);
    }

    @Override
    @Nullable
    public V remove(final long chunk) {
        return this.table.remove(chunk);
    }

    @Override
    public void clear() {
        this.table.clear();
    }

    @Override
    public int size() {
        return this.table.size();
    }

    @Override
    public ObjectSet<Entry<V>> long2ObjectEntrySet() {
        return new AbstractObjectSet<>() {
            @Override
            public ObjectIterator<Entry<V>> iterator() {
                final Iterator<ConcurrentLong2ReferenceChainedHashTable.TableEntry<V>> entries = SharedByChunk.this.table.entryIterator();
                return new ObjectIterator<>() {
                    @Override
                    public boolean hasNext() {
                        return entries.hasNext();
                    }

                    @Override
                    public Entry<V> next() {
                        final ConcurrentLong2ReferenceChainedHashTable.TableEntry<V> entry = entries.next();
                        return new BasicEntry<>(entry.getKey(), entry.getValue());
                    }

                    @Override
                    public void remove() {
                        entries.remove();
                    }
                };
            }

            @Override
            public int size() {
                return SharedByChunk.this.size();
            }
        };
    }
}
