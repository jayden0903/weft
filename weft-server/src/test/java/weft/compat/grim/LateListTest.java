package weft.compat.grim;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LateListTest {

    @Test
    void madeOnceWhenSomebodyLooks() {
        final AtomicInteger made = new AtomicInteger();
        final List<String> made_ = new ArrayList<>(List.of("a", "b"));
        final List<String> late = new LateList<>(() -> {
            made.incrementAndGet();
            return made_;
        });
        assertEquals(0, made.get());
        final StringBuilder seen = new StringBuilder();
        for (final String one : late) {
            seen.append(one);
        }
        assertEquals("ab", seen.toString());
        assertEquals(2, late.size());
        assertSame(made_.get(1), late.get(1));
        assertEquals(1, made.get());
    }

    @Test
    void afterwardsItIsThatList() {
        final List<String> plain = new ArrayList<>(List.of("a", "b", "c"));
        final List<String> late = new LateList<>(() -> new ArrayList<>(List.of("a", "b", "c")));
        for (final List<String> list : List.of(plain, late)) {
            list.add("d");
            list.add(0, "z");
            list.set(1, "A");
            list.remove(2);
            list.removeIf("c"::equals);
            list.addAll(Arrays.asList("x", null));
            list.replaceAll(text -> text + "!");
            list.sort(null);
        }
        assertEquals(plain, late);
        assertEquals(late, plain);
        assertEquals(plain.hashCode(), late.hashCode());
        assertEquals(plain.toString(), late.toString());
        assertArrayEquals(plain.toArray(), late.toArray());
        assertEquals(plain.subList(1, 3), late.subList(1, 3));
        late.clear();
        assertEquals(0, late.size());
        assertNotEquals(plain, late);
    }

    @Test
    void anErrorComesOutWhereSomebodyLooks() {
        final List<String> late = new LateList<>(() -> {
            throw new IllegalStateException("broken");
        });
        assertThrows(IllegalStateException.class, late::size);
        assertThrows(IllegalStateException.class, late::iterator);
    }
}
