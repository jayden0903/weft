package weft.state;

import it.unimi.dsi.fastutil.Hash;
import it.unimi.dsi.fastutil.objects.ObjectOpenCustomHashSet;
import java.util.Arrays;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.shapes.ArrayVoxelShape;
import net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape;
import net.minecraft.world.phys.shapes.CubeVoxelShape;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import weft.Switch;

/**
 * The shapes of the blocks share what is the same in them.
 *
 * <p>Paper works out the faces, boxes and bounds of the shapes of all block states when the server starts and keeps them for each state. The shapes of 28,000 states have
 * 111,000 faces, 86 MB together, but only some hundred of them differ: all walls have the same shapes, and nearly every face is one of a few rectangles. Here a shape that has the
 * same content as an earlier one takes over the insides of that one. It stays an object of its own, so nobody who compares shapes by identity sees a difference.</p>
 *
 * <p>Only for shapes of block states, which live as long as the server. A shape never changes after it was made, only what it remembers is filled in later.</p>
 */
public final class SharedShapes {

    public static final Switch SWITCH = Switch.of("sharedshapes", true);

    private static final Direction[] DIRECTIONS = Direction.values();

    /** The first shape of each content. Guarded by this class. */
    private static final ObjectOpenCustomHashSet<VoxelShape> FIRST = new ObjectOpenCustomHashSet<>(1024, new Content());

    private SharedShapes() {
    }

    /**
     * Fills in what a shape of a block state remembers, as Paper's {@code initCaches}.
     *
     * @param faces also for its faces
     */
    public static synchronized void fill(final VoxelShape shape, final boolean faces) {
        final VoxelShape first = first(shape);
        if (!faces) {
            return;
        }
        if (!first.weft$hasAllFaces()) {
            for (final Direction direction : DIRECTIONS) {
                first.moonrise$getFaceShapeClamped(direction);
                first.getFaceShape(direction);
            }
            first.weft$replaceFaces(SharedShapes::first);
        }
        if (first != shape) {
            shape.weft$takeOver(first);
        }
    }

    private static VoxelShape first(final VoxelShape shape) {
        shape.moonrise$isFullBlock();
        shape.moonrise$occludesFullBlock();
        shape.toAabbs();
        if (!shape.isEmpty()) {
            shape.bounds();
        }
        if (shape == Shapes.block() || shape == Shapes.empty() || !(shape instanceof ArrayVoxelShape || shape instanceof CubeVoxelShape) || shape.shape.getClass() != BitSetDiscreteVoxelShape.class) {
            return shape; // the first two are asked for by identity
        }
        final VoxelShape first = FIRST.addOrGet(shape);
        if (first != shape) {
            shape.weft$takeOver(first);
        }
        return first;
    }

    /** Everything that a shape answers follows from this, down to the last bit of its coordinates. */
    private static final class Content implements Hash.Strategy<VoxelShape> {

        @Override
        public int hashCode(final VoxelShape shape) {
            int hash = Arrays.hashCode(shape.moonrise$getCachedVoxelData().voxelSet());
            hash = 31 * hash + Arrays.hashCode(shape.moonrise$rootCoordinatesX());
            hash = 31 * hash + Arrays.hashCode(shape.moonrise$rootCoordinatesY());
            return 31 * hash + Arrays.hashCode(shape.moonrise$rootCoordinatesZ());
        }

        @Override
        public boolean equals(final VoxelShape a, final VoxelShape b) {
            if (a == b) {
                return true;
            }
            if (a == null || b == null || a.getClass() != b.getClass()) {
                return false;
            }
            final var one = a.moonrise$getCachedVoxelData();
            final var other = b.moonrise$getCachedVoxelData();
            return one.sizeX() == other.sizeX() && one.sizeY() == other.sizeY() && one.sizeZ() == other.sizeZ()
                && one.minFullX() == other.minFullX() && one.minFullY() == other.minFullY() && one.minFullZ() == other.minFullZ()
                && one.maxFullX() == other.maxFullX() && one.maxFullY() == other.maxFullY() && one.maxFullZ() == other.maxFullZ()
                && one.isEmpty() == other.isEmpty() && one.hasSingleAABB() == other.hasSingleAABB()
                && Arrays.equals(one.voxelSet(), other.voxelSet())
                && Double.compare(a.moonrise$offsetX(), b.moonrise$offsetX()) == 0
                && Double.compare(a.moonrise$offsetY(), b.moonrise$offsetY()) == 0
                && Double.compare(a.moonrise$offsetZ(), b.moonrise$offsetZ()) == 0
                && Arrays.equals(a.moonrise$rootCoordinatesX(), b.moonrise$rootCoordinatesX())
                && Arrays.equals(a.moonrise$rootCoordinatesY(), b.moonrise$rootCoordinatesY())
                && Arrays.equals(a.moonrise$rootCoordinatesZ(), b.moonrise$rootCoordinatesZ())
                && a.weft$sameLists(b)
                && a.toAabbs().equals(b.toAabbs()); // may come from another shape, then with other boxes
        }
    }
}
