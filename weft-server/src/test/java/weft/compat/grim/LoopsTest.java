package weft.compat.grim;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;
import weft.compat.ClassSum;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** What {@link Loops} promises to GrimAC. With {@code -Dweft.test.grim=<its jar>} also that the changed classes can be loaded. */
class LoopsTest {

    private record Waiting(int number, Runnable task) {
    }

    /** The rule in GrimAC's words: over all up to the first that waits for a later answer than the next, all but those that wait for the next. */
    private static List<Runnable> expected(final LinkedList<Waiting> all, final int answer) {
        final List<Runnable> due = new ArrayList<>();
        for (final ListIterator<Waiting> i = all.listIterator(); i.hasNext(); ) {
            final Waiting waiting = i.next();
            if (waiting.number > answer + 1) {
                break;
            }
            if (waiting.number != answer + 1) {
                due.add(waiting.task);
                i.remove();
            }
        }
        return due;
    }

    @Test
    void tasksComeInTheSameOrder() throws ReflectiveOperationException {
        final SplittableRandom random = new SplittableRandom(14);
        long due = 0;
        for (int round = 0; round < 300; ++round) {
            final Loops.Tasks tasks = new Loops.Tasks();
            final LinkedList<Waiting> reference = new LinkedList<>();
            int sent = round % 4 == 3 ? Integer.MAX_VALUE - 60 : round;
            int answered = sent;
            final int most = 1 << random.nextInt(9);
            final int late = 1 << random.nextInt(6);
            for (int step = 0; step < 400; ++step) {
                if (random.nextInt(3) == 0) {
                    ++sent;
                }
                for (int n = random.nextInt(most); n > 0; --n) {
                    final int number = switch (random.nextInt(12)) {
                        case 0 -> sent + random.nextInt(-5, 6);
                        case 1, 2, 3, 4, 5 -> sent + 1;
                        default -> sent;
                    };
                    final Runnable task = new Runnable() {
                        @Override
                        public void run() {
                        }
                    };
                    tasks.add(number, task);
                    reference.add(new Waiting(number, task));
                }
                while (sent - answered > late || step == 399 && !reference.isEmpty() && answered - sent < 10) {
                    answered += random.nextInt(20) == 0 ? 2 : 1;
                    final int answer = random.nextInt(20) == 0 ? answered - 1 : answered;
                    final ArrayList<Runnable> got = new ArrayList<>(List.of(this::hashCode));
                    final Runnable before = got.get(0);
                    tasks.take(answer, got);
                    assertSame(before, got.remove(0));
                    final List<Runnable> want = expected(reference, answer);
                    due += want.size();
                    assertEquals(want.size(), got.size());
                    for (int i = 0; i < want.size(); ++i) {
                        assertSame(want.get(i), got.get(i));
                    }
                }
            }
            assertEquals(reference.size(), held(tasks), "what has run is not held any longer");
        }
        assertTrue(due > 1_000_000, "only " + due);
    }

    /** Otherwise one that the collector has not found yet keeps all that came after it. */
    @Test
    void usedPiecesLetGoOfTheNext() throws ReflectiveOperationException {
        assumeTrue(weft.net.Tape.CUT.on());
        final Loops.Tasks tasks = new Loops.Tasks();
        for (int i = 0; i < 100; ++i) {
            tasks.add(i, () -> {
            });
        }
        final Object first = field(tasks, "first");
        final Object second = field(first, "next");
        final ArrayList<Runnable> due = new ArrayList<>();
        tasks.take(20, due);
        assertEquals(21, due.size());
        assertEquals(null, field(first, "next"));
        assertSame(second, field(tasks, "first"));
        tasks.take(200, due);
        assertEquals(100, due.size());
        assertEquals(null, field(second, "next"));
        assertEquals(null, field(tasks, "last"));
    }

    /** How many tasks the pieces hold, wherever in them. */
    private static int held(final Loops.Tasks tasks) throws ReflectiveOperationException {
        int held = 0;
        for (Object piece = field(tasks, "first"); piece != null; piece = field(piece, "next")) {
            for (final Object task : (Object[]) field(piece, "tasks")) {
                held += task == null ? 0 : 1;
            }
        }
        return held;
    }

    private static Object field(final Object of, final String name) throws ReflectiveOperationException {
        final Field field = of.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(of);
    }

    @Test
    void reachCoversEveryBox() {
        for (final float width : new float[]{0.2F, 0.6F, 1.3964844F, 3.6F, 4.0F, 16.0F}) {
            for (final double scale : new double[]{-1.0, 0.0, 0.0625, 0.3, 1.0, 3.0, 15.999, 16.0}) {
                final double half = width * (float) scale / 2.0;
                final double reach = Loops.reach(width > 4.0F, scale);
                assertTrue(reach == 0.0 || reach > Math.abs(half) + 2.0 / 32.0 + 0.1, width + " x " + scale);
                assertTrue(reach > 0.0);
            }
        }
        for (final double scale : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 1.0E300}) {
            assertEquals(0.0, Loops.reach(false, scale));
            assertEquals(0.0, Loops.reach(true, scale));
        }
    }

    @Test
    void changedClassesCanBeLoaded() throws Exception {
        final String file = System.getProperty("weft.test.grim");
        assumeTrue(file != null, "needs -Dweft.test.grim=<jar of GrimAC 2.3.74>");
        final LoopPart part = new LoopPart();
        final Map<String, byte[]> classes = new HashMap<>();
        try (final JarFile jar = new JarFile(Path.of(file).toFile())) {
            for (final Map.Entry<String, String> entry : part.table("2.3.74").entrySet()) {
                final byte[] bytes = jar.getInputStream(jar.getJarEntry(entry.getKey() + ".class")).readAllBytes();
                assertEquals(entry.getValue(), ClassSum.of(bytes), entry.getKey());
                classes.put(entry.getKey() + ".class", bytes);
            }
            final Map<String, byte[]> changed = part.patch("2.3.74", classes);
            assertEquals(11, changed.size());
            final ClassLoader loader = new ClassLoader(LoopsTest.class.getClassLoader()) {
                @Override
                protected Class<?> findClass(final String name) throws ClassNotFoundException {
                    final String path = name.replace('.', '/') + ".class";
                    try {
                        byte[] bytes = changed.get(path);
                        if (bytes == null) {
                            if (jar.getJarEntry(path) == null) {
                                throw new ClassNotFoundException(name);
                            }
                            bytes = jar.getInputStream(jar.getJarEntry(path)).readAllBytes();
                        }
                        return this.defineClass(name, bytes, 0, bytes.length);
                    } catch (final java.io.IOException e) {
                        throw new ClassNotFoundException(name, e);
                    }
                }
            };
            for (final String path : changed.keySet()) {
                // loads and verifies it; some of them ask at once for a server that is not there
                try {
                    assertNotNull(Class.forName(path.substring(0, path.length() - 6).replace('/', '.'), true, loader).getDeclaredMethods());
                } catch (final ExceptionInInitializerError started) {
                    assertNotNull(started.getCause());
                }
            }
        }
    }
}
