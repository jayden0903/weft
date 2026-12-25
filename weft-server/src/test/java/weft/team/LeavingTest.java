package weft.team;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import weft.area.Crew;
import weft.area.Here;
import weft.entity.ClassInfo;
import weft.entity.PlayerIndex;
import weft.entity.Unsafely;
import weft.world.TicketTurn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Block entities come before the second halves of the players. One of them that runs beside such a half must not see where the player goes in it. */
class LeavingTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static Field field(final String name) throws ReflectiveOperationException {
        final Field field = Team.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    @Test
    void whoGoesElsewhereInHisTurnIsSeenThereAfterTheBlockEntities() throws InterruptedException {
        final AtomicReference<Throwable> thrown = new AtomicReference<>();
        final Thread main = new TickThread(() -> {
            try {
                this.eats();
            } catch (final Throwable t) {
                thrown.set(t);
            }
        }, "test main");
        main.setDaemon(true);
        main.start();
        main.join(20_000L);
        assertFalse(main.isAlive(), "hangs");
        assertNull(thrown.get(), () -> thrown.get().toString());
    }

    private void eats() throws ReflectiveOperationException, InterruptedException {
        final ServerPlayer player = Unsafely.allocate(ServerPlayer.class);
        Unsafely.set(Entity.class, "position", player, new Vec3(0.5, 64.0, 0.5));
        Unsafely.set(Entity.class, "weft$classInfo", player, ClassInfo.of(ServerPlayer.class));
        final PlayerIndex index = PlayerIndex.create();
        index.list().add(player);
        assertNotNull(index.slots(index.list()));
        final PlayerIndex.Slot slot = player.weft$playerSlot;

        final Team team = (Team)field("TEAM").get(null);
        final Member own = new Member(0);
        final Member other = new Member(1);
        Crew.start(1);
        Crew.keep(1);
        field("right").set(team, own); // the main thread is at the block entities
        field("isBefore").setBoolean(team, true);
        final CountDownLatch began = new CountDownLatch(1);
        TicketTurn.begin(null, null, () -> { // only to have a thread of the areas
            final Here here = Here.now();
            other.here = here;
            other.runs(0);
            here.turn.member = other;
            began.countDown();
            slot.settle(8.5, 64.0, 0.5);
            here.turn.member = null;
        });
        began.await();
        Thread.sleep(200L);
        final BlockPos seen = slot.standsAt();
        field("isBefore").setBoolean(team, false);
        field("right").set(team, null);
        TicketTurn.over();
        field("right").set(team, null);
        Crew.keep(0);
        Crew.stop();
        assertEquals(new BlockPos(0, 64, 0), seen);
        assertEquals(new BlockPos(8, 64, 0), slot.standsAt());
    }
}
