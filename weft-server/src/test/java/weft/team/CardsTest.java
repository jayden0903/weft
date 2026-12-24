package weft.team;

import ca.spottedleaf.moonrise.common.list.IteratorSafeOrderedReferenceSet;
import com.google.common.collect.ImmutableList;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import weft.area.Here;
import weft.entity.ClassInfo;
import weft.entity.Unsafely;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** What the plan knows of an entity is what the entity is, whoever has written it. */
class CardsTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static <T extends Entity> T entity(final ServerLevel level, final Class<T> clazz, final EntityType<?> type) throws ReflectiveOperationException {
        final T entity = Unsafely.allocate(clazz);
        Unsafely.set(Entity.class, "level", entity, level);
        Unsafely.set(Entity.class, "type", entity, type);
        Unsafely.set(Entity.class, "bb", entity, new AABB(0.0, 0.0, 0.0, 0.25, 0.25, 0.25));
        Unsafely.set(Entity.class, "position", entity, Vec3.ZERO);
        Unsafely.set(Entity.class, "posLock", entity, new Object());
        Unsafely.set(Entity.class, "deltaMovement", entity, Vec3.ZERO);
        Unsafely.set(Entity.class, "passengers", entity, ImmutableList.of());
        Unsafely.set(Entity.class, "weft$classInfo", entity, ClassInfo.of(clazz));
        return entity;
    }

    @Test
    void whoeverGetsOffInTheTurnOfItsVehicleIsNotForgotten() throws InterruptedException {
        final AtomicReference<Throwable> thrown = new AtomicReference<>();
        final Thread main = new ca.spottedleaf.moonrise.common.util.TickThread(() -> {
            try {
                getsOff();
            } catch (final Throwable t) {
                thrown.set(t);
            }
        }, "test main");
        main.start();
        main.join();
        if (thrown.get() != null) {
            throw new AssertionError(thrown.get());
        }
    }

    private static void getsOff() throws ReflectiveOperationException {
        final ServerLevel level = Unsafely.allocate(ServerLevel.class);
        final Boat boat = entity(level, Boat.class, EntityType.OAK_BOAT);
        final ItemEntity rider = entity(level, ItemEntity.class, EntityType.ITEM);
        Unsafely.set(Entity.class, "passengers", boat, ImmutableList.of(rider));
        final IteratorSafeOrderedReferenceSet<Entity> list = new IteratorSafeOrderedReferenceSet<>();
        list.add(boat);
        list.add(rider);
        final Cards cards = new Cards(list);
        cards.update();

        final Constructor<Team> make = Team.class.getDeclaredConstructor();
        make.setAccessible(true);
        final Team team = make.newInstance();
        final CardPlan plan = new CardPlan();
        plan.prepare(cards, 2, 1, 1.0);
        Unsafely.set(Team.class, "plan", team, plan);
        Unsafely.set(Team.class, "cards", team, cards);
        final Member member = new Member(0);
        member.here = Here.now();
        final Method begin = Team.class.getDeclaredMethod("begin", int.class, Entity.class, Member.class);
        final Method end = Team.class.getDeclaredMethod("end", Member.class);
        begin.setAccessible(true);
        end.setAccessible(true);

        begin.invoke(team, 0, boat, member);
        Unsafely.set(Entity.class, "passengers", boat, ImmutableList.of()); // a listener throws it out
        end.invoke(team, member);
        rider.setDeltaMovement(new Vec3(5.0, 0.0, 0.0)); // and somebody pushes it after that
        assertNotNull(cards.compare(1));
        cards.update(); // before the next plan
        assertNull(cards.compare(1));
        assertNull(cards.compare(0));
    }
}
