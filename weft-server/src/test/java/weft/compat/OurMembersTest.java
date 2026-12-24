package weft.compat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import org.junit.jupiter.api.Test;

/** Plugins that look for a member of the server by its types. */
class OurMembersTest {

    /** Stands for a class of a plugin. */
    public static class Asks implements Function<Class<?>, List<Member[]>> {

        @Override
        public List<Member[]> apply(final Class<?> type) {
            final Function<Class<?>, Method[]> methods = Class::getDeclaredMethods;
            final Function<Class<?>, Field[]> fields = Class::getDeclaredFields;
            return List.of(type.getDeclaredMethods(), type.getMethods(), type.getDeclaredFields(), type.getFields(), methods.apply(type), fields.apply(type));
        }
    }

    private static byte[] bytes(final Class<?> type) throws Exception {
        try (InputStream in = type.getResourceAsStream("/" + type.getName().replace('.', '/') + ".class")) {
            return in.readAllBytes();
        }
    }

    @SuppressWarnings("unchecked")
    private static Function<Class<?>, List<Member[]>> woven() throws Exception {
        final byte[] bytes = OurMembers.weave(bytes(Asks.class));
        final Class<?> type = new ClassLoader(OurMembersTest.class.getClassLoader()) {
            Class<?> define() {
                return this.defineClass(Asks.class.getName(), bytes, 0, bytes.length);
            }
        }.define();
        return (Function<Class<?>, List<Member[]>>)type.getDeclaredConstructor().newInstance();
    }

    @Test
    void aPluginSeesNoneOfOurs() throws Exception {
        for (final Class<?> type : List.of(ChunkMap.TrackedEntity.class, ServerPlayer.class)) {
            final List<Member[]> all = new Asks().apply(type);
            final List<Member[]> seen = woven().apply(type);
            assertEquals(all.size(), seen.size());
            for (int i = 0; i < all.size(); ++i) {
                assertSame(all.get(i).getClass(), seen.get(i).getClass());
                assertTrue(Arrays.stream(all.get(i)).anyMatch(member -> member.getName().contains("weft$")) || i == 3, "nothing to hide in " + type + " " + i);
                assertArrayEquals(Arrays.stream(all.get(i)).filter(member -> !member.getName().toLowerCase(java.util.Locale.ROOT).contains("weft")).toArray(), seen.get(i)); // and the others in their order
            }
        }
    }

    @Test
    void othersAreAsTheyAre() throws Exception {
        final List<Member[]> all = new Asks().apply(String.class);
        final List<Member[]> seen = woven().apply(String.class);
        for (int i = 0; i < all.size(); ++i) {
            assertArrayEquals(all.get(i), seen.get(i));
        }
        final byte[] asksNothing = bytes(ServerPlayer.class);
        assertSame(asksNothing, OurMembers.weave(asksNothing));
        assertFalse(Arrays.equals(bytes(Asks.class), OurMembers.weave(bytes(Asks.class))));
        final byte[] broken = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12};
        assertSame(broken, OurMembers.weave(broken));
    }
}
