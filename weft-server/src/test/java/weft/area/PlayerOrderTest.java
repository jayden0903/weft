package weft.area;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/** An area remembers in which order the connections of its players tick, as long as these are its players. */
class PlayerOrderTest {

    private static Unsafe unsafe;

    @BeforeAll
    static void start() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        unsafe = (Unsafe) field.get(null);
    }

    private static Field field(final String name) throws Exception {
        final Field field = Area.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static ServerPlayer player() throws Exception {
        return (ServerPlayer) unsafe.allocateInstance(ServerPlayer.class);
    }

    @Test
    void whoLeavesIsForgotten() throws Exception {
        final ServerPlayer a = player(), b = player(), c = player();
        final ServerPlayer[] inOrder = {b, a};
        final List<List<ServerPlayer>> later = List.of(List.of(a), List.of(a, c), List.of(b, a), List.of(a, b, c));
        for (final List<ServerPlayer> now : later) {
            final Area area = area(a, b, inOrder);
            assertSame(inOrder, area.inOrder(new ArrayList<>(List.of(a, b))));
            assertNull(area.inOrder(now));
            assertEmpty(area);
        }
        final Area area = area(a, b, inOrder);
        area.forgetOrder(); // nobody is here any more
        assertEmpty(area);
    }

    private static Area area(final ServerPlayer a, final ServerPlayer b, final ServerPlayer[] inOrder) throws Exception {
        final Area area = new Area(null, 0, false);
        field("sortedPlayers").set(area, new ServerPlayer[] {a, b});
        field("sortedInOrder").set(area, inOrder);
        return area;
    }

    private static void assertEmpty(final Area area) throws Exception {
        assertEquals(0, ((ServerPlayer[]) field("sortedPlayers").get(area)).length);
        assertEquals(0, ((ServerPlayer[]) field("sortedInOrder").get(area)).length);
    }
}
