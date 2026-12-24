package weft.compat.grim;

import java.util.AbstractList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.RandomAccess;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/** A list that is made when somebody looks into it for the first time. From then on it is that list. */
public final class LateList<E> extends AbstractList<E> implements RandomAccess {

    private @Nullable Supplier<List<E>> maker;
    private volatile @Nullable List<E> made;

    public LateList(final Supplier<List<E>> maker) {
        this.maker = maker;
    }

    private List<E> list() {
        final List<E> list = this.made;
        return list != null ? list : this.make();
    }

    private synchronized List<E> make() {
        List<E> list = this.made;
        if (list == null) {
            this.made = list = this.maker.get();
            this.maker = null;
        }
        return list;
    }

    @Override
    public int size() {
        return this.list().size();
    }

    @Override
    public E get(final int index) {
        return this.list().get(index);
    }

    @Override
    public E set(final int index, final E element) {
        return this.list().set(index, element);
    }

    @Override
    public void add(final int index, final E element) {
        this.list().add(index, element);
    }

    @Override
    public boolean add(final E element) {
        return this.list().add(element);
    }

    @Override
    public boolean addAll(final Collection<? extends E> elements) {
        return this.list().addAll(elements);
    }

    @Override
    public E remove(final int index) {
        return this.list().remove(index);
    }

    @Override
    public void clear() {
        this.list().clear();
    }

    @Override
    public Iterator<E> iterator() {
        return this.list().iterator();
    }

    @Override
    public ListIterator<E> listIterator(final int index) {
        return this.list().listIterator(index);
    }

    @Override
    public Object[] toArray() {
        return this.list().toArray();
    }

    @Override
    public boolean equals(final Object other) {
        return other == this || this.list().equals(other);
    }

    @Override
    public int hashCode() {
        return this.list().hashCode();
    }
}
