package weft.area;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import weft.net.ChunkSends;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A tick that has failed ends the server. Paper saves the worlds then, whatever it was. */
class StopTest {

    private static final class Nothing extends Beside {
        private Nothing() {
            super(null, 0);
        }

        private void end() {
            this.leave();
        }
    }

    @Test
    void aChunkThatCannotBeSentDoesNotStandInTheWayOfSaving() throws InterruptedException {
        final AtomicReference<Throwable> thrown = new AtomicReference<>();
        final Thread main = new ca.spottedleaf.moonrise.common.util.TickThread(() -> {
            try {
                Crew.start(2);
                final Area area = new Area(null, 0, false);
                final Class<?> kind = Class.forName("weft.net.ChunkSends$Crowd");
                final Constructor<?> make = kind.getDeclaredConstructor(Area.class, int.class);
                make.setAccessible(true);
                final Beside crowd = (Beside)make.newInstance(area, 0);
                final Constructor<?> note = Class.forName("weft.net.ChunkSends$Crowd$Note").getDeclaredConstructors()[0];
                note.setAccessible(true);
                final Field field = ChunkSends.class.getDeclaredField("crowd");
                field.setAccessible(true);
                field.set(null, crowd);
                assertTrue(Crew.beside(crowd));
                crowd.add((Beside.Piece)note.newInstance(crowd, null, null, null, null, 1)); // its packet cannot be made
                assertThrows(NullPointerException.class, ChunkSends::beforeForeignCode);
                assertThrows(NullPointerException.class, ChunkSends::beforeForeignCode); // and nobody else gets anything either
                ChunkSends.stop();
                ChunkSends.beforeForeignCode(); // the listeners of a plugin that ends, a player who leaves
                ChunkSends.over();
                final Nothing next = new Nothing();
                assertTrue(Crew.beside(next));
                next.end();
                ChunkSends.stop(); // twice is once
                Crew.stop();
            } catch (final Throwable t) {
                thrown.set(t);
            }
        }, "test main");
        main.start();
        main.join(60_000L);
        assertFalse(main.isAlive(), "hangs");
        assertNull(thrown.get(), () -> thrown.get().toString());
    }
}
