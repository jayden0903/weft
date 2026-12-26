package weft.team;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.papermc.paper.event.entity.EntityMoveEvent;
import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.plugin.RegisteredListener;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** What is shared follows from who listens and from what is there, and from nothing else. */
class RouteTest {

    private static final int ALL = Route.TURNS | Route.PLAYERS | Route.TRACKER;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        assumeTrue(Team.LEAST == 64 && PlayerTurns.LEAST == 16);
    }

    private static final class Ear implements AutoCloseable {

        private final HandlerList list;
        private final RegisteredListener listener = new RegisteredListener(new Listener() { }, (listener, event) -> { }, EventPriority.NORMAL, null, false);

        private Ear(final HandlerList list) {
            this.list = list;
            list.register(this.listener);
            Route.look();
        }

        @Override
        public void close() {
            this.list.unregister(this.listener);
            Route.look();
        }
    }

    private static Route place(final int turns, final int stops, final int players, final int fighters) {
        final Route route = new Route();
        route.counted(turns, stops, turns / 2, 0, 0, players, fighters);
        return route;
    }

    @Test
    void aTownIsShared() {
        Route.look();
        assertEquals(ALL, place(2000, 0, 100, 0).kinds(2000, 100, 2000, false));
        try (Ear damage = new Ear(EntityDamageEvent.getHandlerList()); Ear heals = new Ear(EntityRegainHealthEvent.getHandlerList())) { // as on nearly every server
            assertEquals(ALL, place(2000, 0, 100, 0).kinds(2000, 100, 2000, false));
            assertEquals(ALL, place(2000, 2, 100, 12).kinds(2000, 100, 2000, false)); // somebody fights in a corner
        }
    }

    @Test
    void aFightIsNotIfSomebodyListens() {
        Route.look();
        final Route fight = place(380, 0, 150, 120);
        assertEquals(ALL, fight.kinds(380, 150, 380, false), "nobody hears it");
        try (Ear heals = new Ear(EntityRegainHealthEvent.getHandlerList())) {
            assertEquals(Route.TURNS | Route.TRACKER, fight.kinds(380, 150, 380, false));
            try (Ear damage = new Ear(EntityDamageEvent.getHandlerList())) {
                assertEquals(0, fight.kinds(380, 150, 380, false), "the tracker alone is not worth it");
                assertEquals(Route.TRACKER, fight.kinds(380, 150, 1500, false));
                try (Ear velocity = new Ear(PlayerVelocityEvent.getHandlerList())) {
                    assertEquals(0, fight.kinds(380, 150, 1500, false));
                }
                final Route farm = place(4000, 0, 20, 20); // they are few among the others
                assertEquals(Route.TURNS | Route.TRACKER, farm.kinds(4000, 20, 4000, false));
            }
            assertEquals(Route.TURNS | Route.TRACKER, fight.kinds(380, 150, 380, false), "a plugin was unloaded");
        }
        assertEquals(ALL, fight.kinds(380, 150, 380, false));
    }

    @Test
    void whatRunsAloneStopsTheOthers() {
        Route.look();
        assertEquals(ALL, place(2000, 20, 100, 0).kinds(2000, 100, 2000, false));
        assertEquals(Route.PLAYERS | Route.TRACKER, place(2000, 21, 100, 0).kinds(2000, 100, 2000, false));
        assertEquals(ALL, place(100, 2, 100, 0).kinds(100, 100, 200, false), "two stops are no reason");
        final Route place = place(2000, 0, 100, 0);
        place.hadStops(40, 2000);
        assertEquals(Route.PLAYERS | Route.TRACKER, place.kinds(2000, 100, 2000, false));
    }

    @Test
    void someEventsComeInEveryTurn() {
        final Route route = place(2000, 0, 100, 0);
        try (Ear moves = new Ear(EntityMoveEvent.getHandlerList())) {
            assertEquals(Route.PLAYERS | Route.TRACKER, route.kinds(2000, 100, 2000, false));
        }
        try (Ear tracks = new Ear(PlayerTrackEntityEvent.getHandlerList())) {
            assertEquals(Route.TURNS | Route.PLAYERS, route.kinds(2000, 100, 2000, false));
        }
    }

    @Test
    void littleIsNotShared() {
        Route.look();
        final Route route = place(80, 0, 20, 0);
        assertEquals(0, route.kinds(63, 15, 191, false));
        assertEquals(0, route.kinds(80, 20, 80, false)); // 480
        assertEquals(Route.TURNS | Route.PLAYERS, route.kinds(90, 20, 90, false)); // 520
        assertEquals(Route.TURNS | Route.PLAYERS, route.kinds(80, 20, 80, true), "one less does not send them away");
        assertEquals(0, route.kinds(70, 12, 80, true));
    }

    @Test
    void everythingIsSharedIfNobodyHasDecided() {
        final Route route = new Route();
        assertTrue(route.shares(Route.TURNS) && route.shares(Route.PLAYERS) && route.shares(Route.TRACKER) && route.sharesFront());
        assertFalse(route.isHeard());
    }
}
