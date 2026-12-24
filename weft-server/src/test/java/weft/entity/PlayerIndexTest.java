package weft.entity;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.lang.reflect.Field;
import java.util.ArrayList;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import weft.state.AreaState;
import weft.state.Shared;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** While several areas tick, a listener moves a player of another place. What was known about the distances before must not count afterwards. */
class PlayerIndexTest {

    private static final double FAR = 50_000.0;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** A level whose land ends at x = 1000. */
    private static ServerLevel level() throws ReflectiveOperationException {
        final ServerLevel level = Unsafely.allocate(ServerLevel.class);
        final AreaState area = new AreaState(level, false);
        final ArrayList<AreaState> areas = new ArrayList<>();
        areas.add(area);
        Unsafely.set(ServerLevel.class, "weft$areaStates", level, areas);
        level.weft$areaAt = (chunkX, chunkZ) -> chunkX << 4 < 1000 ? area : null;
        return level;
    }

    private static ServerPlayer player(final double x) throws ReflectiveOperationException {
        final ServerPlayer player = Unsafely.allocate(ServerPlayer.class);
        Unsafely.set(Entity.class, "position", player, new Vec3(x, 64.0, 0.0));
        Unsafely.set(Entity.class, "weft$classInfo", player, ClassInfo.of(ServerPlayer.class));
        return player;
    }

    private static Field field(final Class<?> owner, final String name) throws ReflectiveOperationException {
        final Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void share(final boolean shared) throws ReflectiveOperationException {
        field(Shared.class, "shared").setBoolean(null, shared);
    }

    /** @return how far somebody can have come since an answer from before the move, as the mobs of the next tick see it */
    private static double wayAfterMove(final double from, final double to) throws ReflectiveOperationException {
        final ServerLevel level = level();
        final PlayerIndex index = PlayerIndex.create();
        index.list().add(player(0.0));
        index.list().add(player(from));
        final PlayerIndex.Slots before = index.slots(index.list());
        assertNotNull(before);
        index.front(level);
        final double since = before.clock().start(); // what a mob keeps with its answer
        share(true);
        try {
            index.list().get(1).weft$playerSlot.moved(to, 64.0, 0.0);
        } finally {
            share(false);
            index.back();
        }
        final PlayerIndex.Slots after = index.slots(index.list());
        assertNotNull(after);
        return after.clock().now() - since;
    }

    private static void onTickThread(final java.util.concurrent.Callable<Void> test) throws InterruptedException {
        final Throwable[] thrown = {null};
        final TickThread thread = new TickThread(() -> {
            try {
                final Field server = field(MinecraftServer.class, "SERVER");
                final Object before = server.get(null);
                final MinecraftServer own = Unsafely.allocate(DedicatedServer.class);
                Unsafely.set(MinecraftServer.class, "serverThread", own, Thread.currentThread());
                server.set(null, own);
                try {
                    test.call();
                } finally {
                    server.set(null, before);
                }
            } catch (final Throwable t) {
                t.printStackTrace();
                thrown[0] = t;
            }
        }, "player index test");
        thread.start();
        thread.join();
        assertNull(thrown[0], () -> String.valueOf(thrown[0]));
    }

    @Test
    void clockKnowsOfMoveOutOfAnArea() throws InterruptedException {
        onTickThread(() -> {
            final double way = wayAfterMove(500.0, 20.0);
            assertTrue(way >= 480.0, () -> "only " + way);
            return null;
        });
    }

    @Test
    void clockKnowsOfMoveOutOfLandThatIsNotLoaded() throws InterruptedException {
        onTickThread(() -> {
            final double way = wayAfterMove(FAR, 20.0);
            assertTrue(way >= DistanceClock.RESET, () -> "only " + way);
            return null;
        });
    }
}
