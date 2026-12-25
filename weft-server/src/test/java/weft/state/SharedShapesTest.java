package weft.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The shapes of all block states answer what a shape of their own would. */
class SharedShapesTest {

    @BeforeAll
    static void start() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void everyShapeAnswersAsOneOfItsOwn() {
        assumeTrue(SharedShapes.SWITCH.enabled());
        final Set<VoxelShape> faces = Collections.newSetFromMap(new IdentityHashMap<>());
        int shapes = 0;
        for (final BlockState state : Block.BLOCK_STATE_REGISTRY) {
            for (final VoxelShape shape : new VoxelShape[] {state.getOcclusionShape(), state.moonrise$hasCache() ? state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) : Shapes.empty()}) {
                if (shape.isEmpty() || shape == Shapes.block()) {
                    continue;
                }
                ++shapes;
                final VoxelShape own = shape.move(0.0, 0.0, 0.0); // the same content, nothing worked out yet
                same(state, own, shape);
                for (final Direction direction : Direction.values()) {
                    same(state, own.getFaceShape(direction), shape.getFaceShape(direction));
                    same(state, own.moonrise$getFaceShapeClamped(direction), shape.moonrise$getFaceShapeClamped(direction));
                    faces.add(shape.getFaceShape(direction));
                }
            }
        }
        assertTrue(shapes > 10_000, () -> "only few shapes");
        assertTrue(faces.size() < shapes / 10, () -> faces.size() + " faces are not shared");
    }

    /** A new set of tags works out all states again. */
    @Test
    void stillTheSameAfterAReload() {
        final BlockState state = net.minecraft.world.level.block.Blocks.COBBLESTONE_WALL.defaultBlockState();
        final VoxelShape before = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        final VoxelShape face = before.getFaceShape(Direction.UP);
        state.initCache();
        same(state, before, state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO));
        if (SharedShapes.SWITCH.enabled()) {
            assertSame(face, state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).getFaceShape(Direction.UP));
        }
    }

    private static void same(final BlockState state, final VoxelShape expected, final VoxelShape shape) {
        if (expected == shape) {
            return;
        }
        assertEquals(expected.isEmpty(), shape.isEmpty(), state::toString);
        assertEquals(expected == Shapes.block(), shape == Shapes.block(), state::toString);
        if (expected.isEmpty()) {
            return;
        }
        assertEquals(expected.toAabbs(), shape.toAabbs(), state::toString);
        assertEquals(expected.bounds(), shape.bounds(), state::toString);
        assertEquals(expected.moonrise$isFullBlock(), shape.moonrise$isFullBlock(), state::toString);
        assertEquals(expected.moonrise$occludesFullBlock(), shape.moonrise$occludesFullBlock(), state::toString);
        assertEquals(expected.moonrise$getSingleAABBRepresentation(), shape.moonrise$getSingleAABBRepresentation(), state::toString);
        for (final Direction.Axis axis : Direction.Axis.values()) {
            assertEquals(expected.getCoords(axis), shape.getCoords(axis), state::toString);
            assertEquals(expected.shape.getSize(axis), shape.shape.getSize(axis), state::toString);
        }
        for (int x = 0; x < expected.shape.getXSize(); ++x) {
            for (int y = 0; y < expected.shape.getYSize(); ++y) {
                for (int z = 0; z < expected.shape.getZSize(); ++z) {
                    assertEquals(expected.shape.isFull(x, y, z), shape.shape.isFull(x, y, z), state::toString);
                }
            }
        }
    }
}
