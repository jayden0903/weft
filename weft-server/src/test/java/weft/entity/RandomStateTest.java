package weft.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.ThreadUnsafeRandom;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class RandomStateTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** An entity without a level: only its generator is used. */
    private static Entity entity(final RandomSource random) throws ReflectiveOperationException {
        final Entity entity = Unsafely.allocate(ItemEntity.class);
        Unsafely.set(Entity.class, "random", entity, random);
        return entity;
    }

    private static String draw(final RandomSource random) {
        final StringBuilder out = new StringBuilder();
        for (int i = 0; i < 20; ++i) {
            out.append(random.nextInt(1000)).append(' ').append(random.nextGaussian()).append(' ');
        }
        return out.toString();
    }

    @Test
    void theSharedGeneratorOfTheEntitiesGoesBack() throws ReflectiveOperationException {
        final Entity entity = entity(Entity.SHARED_RANDOM);
        for (int gaussians = 0; gaussians < 2; ++gaussians) { // with and without the second number of a pair
            entity.random.nextGaussian();
            final RandomState state = entity.weft$randomState();
            assertNotNull(state);
            final String first = draw(entity.random);
            entity.weft$restoreRandom(state);
            assertTrue(state.isSame(entity.weft$randomState()));
            assertEquals(first, draw(entity.random));
        }
    }

    @Test
    void anotherGeneratorIsNotTouched() throws ReflectiveOperationException {
        final RandomSource original = Entity.SHARED_RANDOM;
        final RandomState state = entity(original).weft$randomState();
        try {
            Entity.SHARED_RANDOM = new ThreadUnsafeRandom(1L); // as a plugin can do
            final Entity younger = entity(Entity.SHARED_RANDOM);
            assertNull(younger.weft$randomState());
            assertThrows(IllegalArgumentException.class, () -> younger.weft$restoreRandom(state));
            assertNotNull(entity(original).weft$randomState(), "older entities keep theirs");
            final Entity other = entity(RandomSource.create(1L)); // of another class
            assertNull(other.weft$randomState());
            assertThrows(IllegalArgumentException.class, () -> other.weft$restoreRandom(state));
        } finally {
            Entity.SHARED_RANDOM = original;
        }
    }

    @Test
    void copiesCarryTheSecondNumber() {
        final ThreadUnsafeRandom random = new ThreadUnsafeRandom(5L);
        random.nextGaussian();
        final ThreadUnsafeRandom copy = random.weft$copy();
        assertTrue(copy.weft$sameState(random));
        assertEquals(draw(random), draw(copy));
    }
}
