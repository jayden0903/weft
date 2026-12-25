package weft.compat.grim;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;
import weft.compat.ClassSum;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** That nobody notices whether the land is shared. The second test works on GrimAC's own classes and needs {@code -Dweft.test.grim=<its jar>}. */
class SectionsTest {

    private record Thing(int kind, byte[] big) {
    }

    @Test
    void theFirstOneIsUsedWhileSomebodyHasIt() throws InterruptedException {
        final Thing first = new Thing(1, new byte[0]);
        assertSame(first, Sections.common(77, first, Object::equals));
        final Thing second = new Thing(1, first.big);
        assertSame(first, Sections.common(77, second, Object::equals));
        final Thing sameSum = new Thing(2, first.big);
        assertSame(sameSum, Sections.common(77, sameSum, Object::equals), "only the sum is the same");
        assertSame(first, Sections.common(77, second, Object::equals));
        assertEquals("77", Sections.common(77, "77", (a, b) -> {
            throw new AssertionError("not of the same class");
        }));
        final int size = Sections.size();
        for (int i = 0; i < 50; ++i) {
            Sections.common(1000 + i, new Thing(i, new byte[1000]), Object::equals);
        }
        for (int i = 0; i < 100 && Sections.size() > size; ++i) {
            System.gc();
            Thread.sleep(20);
            Sections.common(77, second, Object::equals);
        }
        assertEquals(size, Sections.size(), "nothing stays that nobody has");
        assertSame(first, Sections.common(77, second, Object::equals));
    }

    @Test
    void sharedLandIsTheSameLand() throws Exception {
        final String file = System.getProperty("weft.test.grim");
        assumeTrue(file != null, "needs -Dweft.test.grim=<jar of GrimAC 2.3.74>");
        final SectionPart part = new SectionPart();
        final Map<String, byte[]> classes = new HashMap<>();
        try (final JarFile jar = new JarFile(Path.of(file).toFile())) {
            for (final Map.Entry<String, String> entry : part.table("2.3.74").entrySet()) {
                final byte[] bytes = jar.getInputStream(jar.getJarEntry(entry.getKey() + ".class")).readAllBytes();
                assertEquals(entry.getValue(), ClassSum.of(bytes), entry.getKey());
                classes.put(entry.getKey() + ".class", bytes);
            }
            final Map<String, byte[]> changed = part.patch("2.3.74", classes);
            assertEquals(3, changed.size());
            final ClassLoader loader = new ClassLoader(SectionsTest.class.getClassLoader()) {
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
                assertNotNull(Class.forName(path.substring(0, path.length() - 6).replace('/', '.'), false, loader).getDeclaredMethods());
            }
            compare(loader);
        }
    }

    private static final String LAND = "ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.chunk.";

    private static void compare(final ClassLoader loader) throws Exception {
        final Class<?> section = loader.loadClass(LAND + "impl.v_1_18.Chunk_v1_18"), data = loader.loadClass(LAND + "palette.DataPalette");
        final Method common = section.getMethod("weft$common"), own = section.getMethod("weft$own"), isShared = section.getMethod("weft$isShared");
        final Method id = section.getMethod("getBlockId", int.class, int.class, int.class), count = section.getMethod("getBlockCount");
        final Method landOf = section.getMethod("getChunkData"), set = data.getMethod("set", int.class, int.class, int.class, int.class);
        final Random random = new Random(5);
        for (int round = 0; round < 120; ++round) {
            final long seed = random.nextLong();
            final int states = new int[]{1, 2, 9, 16, 17, 60, 256, 300, 3000}[round % 9];
            final Object plain = make(loader, seed, states), first = make(loader, seed, states), second = make(loader, seed, states);
            final Object shared = common.invoke(first);
            assertSame(first, shared);
            assertSame(shared, common.invoke(shared));
            assertSame(shared, common.invoke(second));
            assertTrue((boolean) isShared.invoke(shared));
            final Object other = make(loader, seed + 1, states);
            if (!sameBlocks(id, plain, other)) {
                assertNotSame(shared, common.invoke(other));
            }
            assertTrue(sameBlocks(id, plain, shared));
            // whoever changes a block has one of his own, which goes the same way as one that was never shared
            final Object mine = own.invoke(shared);
            assertFalse((boolean) isShared.invoke(mine));
            assertEquals(count.invoke(plain), count.invoke(mine));
            for (int i = 0; i < 400; ++i) {
                final int x = random.nextInt(16), y = random.nextInt(16), z = random.nextInt(16), state = random.nextInt(4) == 0 ? random.nextInt(20000) : random.nextInt(states);
                assertEquals(set.invoke(landOf.invoke(plain), x, y, z, state), set.invoke(landOf.invoke(mine), x, y, z, state));
            }
            assertTrue(sameBlocks(id, plain, mine));
            assertTrue(sameBlocks(id, make(loader, seed, states), shared), "the shared one stays");
        }
    }

    private static boolean sameBlocks(final Method id, final Object one, final Object other) throws ReflectiveOperationException {
        for (int i = 0; i < 4096; ++i) {
            if (!id.invoke(one, i & 15, i >> 8, i >> 4 & 15).equals(id.invoke(other, i & 15, i >> 8, i >> 4 & 15))) {
                return false;
            }
        }
        return true;
    }

    /** As it is read from a packet: one state, a list, a list with a table, or the states themselves. */
    private static Object make(final ClassLoader loader, final long seed, final int states) throws Exception {
        final Random random = new Random(seed);
        final Class<?> palettes = loader.loadClass(LAND + "palette.Palette"), storages = loader.loadClass(LAND + "storage.BaseStorage"), types = loader.loadClass(LAND + "palette.PaletteType");
        final Object type = types.getField("CHUNK").get(null);
        final Object palette;
        Object storage = null;
        if (states == 1) {
            palette = loader.loadClass(LAND + "palette.SingletonPalette").getConstructor(int.class).newInstance(random.nextInt(1000));
        } else {
            final int bits = states > 256 ? 15 : Math.max(4, 32 - Integer.numberOfLeadingZeros(states - 1));
            if (bits == 15) {
                final Field instance = loader.loadClass(LAND + "palette.GlobalPalette").getField("INSTANCE");
                palette = instance.get(null);
            } else {
                final Set<Integer> list = new LinkedHashSet<>();
                while (list.size() < states) {
                    list.add(random.nextInt(20000));
                }
                final int[] ids = list.stream().mapToInt(Integer::intValue).toArray();
                if (bits == 4) {
                    palette = loader.loadClass(LAND + "palette.ListPalette").getConstructor(int.class, int[].class).newInstance(bits, ids);
                } else {
                    palette = loader.loadClass(LAND + "palette.MapPalette").getConstructor(int.class).newInstance(bits);
                    for (final int state : ids) {
                        palettes.getMethod("stateToId", int.class).invoke(palette, state);
                    }
                }
            }
            storage = loader.loadClass(LAND + "storage.BitStorage").getConstructor(int.class, int.class).newInstance(bits, 4096);
            final Method put = storages.getMethod("set", int.class, int.class);
            for (int i = 0; i < 4096; ++i) {
                put.invoke(storage, i, random.nextInt(states));
            }
        }
        final Class<?> data = loader.loadClass(LAND + "palette.DataPalette");
        final Object land = data.getConstructor(palettes, storages, types).newInstance(palette, storage, type);
        for (final Constructor<?> constructor : loader.loadClass(LAND + "impl.v_1_18.Chunk_v1_18").getConstructors()) {
            if (constructor.getParameterCount() == 5) {
                final Class<?> version = constructor.getParameterTypes()[0];
                return constructor.newInstance(Array.get(version.getEnumConstants(), 3), random.nextInt(4097), 0, land, null);
            }
        }
        throw new AssertionError();
    }
}
