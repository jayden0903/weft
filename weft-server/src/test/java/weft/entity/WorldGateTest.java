package weft.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.border.WorldBorder;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.RegisteredListener;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import weft.MainEpoch;

class WorldGateTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static ServerLevel level(final WorldBorder border) throws ReflectiveOperationException {
        final ServerLevel level = Unsafely.allocate(ServerLevel.class);
        Unsafely.set(Level.class, "worldBorder", level, border);
        return level;
    }

    @Test
    void theBorderCounts() throws ReflectiveOperationException {
        final WorldBorder border = new WorldBorder();
        final ServerLevel level = level(border);
        int gate = WorldGate.of(level);
        assertEquals(gate, WorldGate.of(level));
        final Runnable[] changes = {
            () -> border.setCenter(5.0, 5.0), () -> border.setSize(100.0), () -> border.setDamagePerBlock(1.0), () -> border.setDamageSafeZone(1.0),
            () -> border.setAbsoluteMaxSize(1000)
        };
        for (final Runnable change : changes) {
            change.run();
            assertNotEquals(gate, WorldGate.of(level));
            gate = WorldGate.of(level);
            assertEquals(gate, WorldGate.of(level));
        }
    }

    @Test
    void nothingHoldsWhileTheBorderMoves() throws ReflectiveOperationException, InterruptedException {
        final WorldBorder border = new WorldBorder();
        final ServerLevel level = level(border);
        final int before = WorldGate.of(level);
        border.lerpSizeBetween(100.0, 50.0, 20L);
        final int moving = WorldGate.of(level);
        assertNotEquals(before, moving);
        assertNotEquals(moving, WorldGate.of(level));
        Thread.sleep(30L);
        border.tick();
        final int after = WorldGate.of(level);
        assertEquals(after, WorldGate.of(level));
        assertNotEquals(before, after);
        assertNotEquals(moving, after);
    }

    @Test
    void listenersCountAfterTheNextEvent() throws ReflectiveOperationException {
        final ServerLevel level = level(new WorldBorder());
        final HandlerList list = new HandlerList();
        WorldGate.watch(list);
        final int without = WorldGate.of(level);
        MainEpoch.changed();
        assertEquals(without, WorldGate.of(level), "an event alone changes nothing");
        list.register(new RegisteredListener(new Listener() { }, (listener, event) -> { }, EventPriority.NORMAL, null, false));
        MainEpoch.changed();
        assertNotEquals(without, WorldGate.of(level));
    }
}
