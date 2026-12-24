package weft.worldgen;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape;
import net.minecraft.world.phys.shapes.DiscreteVoxelShape;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The outer faces of a tree or a piece of a building, whose blocks have to be told about their neighbours. The original asks for every cell of the box in each of the three
 * directions; here a row of cells is one word, and the places where it changes are its faces, in the same order.
 */
public final class ShapeEdge {

    public static final Switch SWITCH = Switch.of("gen.trees", true);

    private ShapeEdge() {
    }

    public static void forAllFaces(final DiscreteVoxelShape shape, final DiscreteVoxelShape.IntFaceConsumer consumer) {
        final int sizeX = shape.getXSize();
        final int sizeY = shape.getYSize();
        final int sizeZ = shape.getZSize();
        if (!SWITCH.on() || !(shape instanceof BitSetDiscreteVoxelShape bits) || Math.max(sizeX, Math.max(sizeY, sizeZ)) > 63) {
            shape.forAllFaces(consumer);
            return;
        }
        if (Weft.VERIFY) {
            final List<String> paper = new ArrayList<>();
            final List<String> own = new ArrayList<>();
            shape.forAllFaces((direction, x, y, z) -> paper.add(direction + " " + x + " " + y + " " + z));
            faces(bits.storage, sizeX, sizeY, sizeZ, (direction, x, y, z) -> own.add(direction + " " + x + " " + y + " " + z));
            Verify.check("gen.trees faces", paper.equals(own), () -> own + " is " + paper);
        }
        faces(bits.storage, sizeX, sizeY, sizeZ, consumer);
    }

    private static void faces(final BitSet cells, final int sizeX, final int sizeY, final int sizeZ, final DiscreteVoxelShape.IntFaceConsumer consumer) {
        final long[] alongZ = new long[sizeX * sizeY];
        final long[] alongY = new long[sizeZ * sizeX];
        final long[] alongX = new long[sizeY * sizeZ];
        for (int cell = cells.nextSetBit(0); cell >= 0; cell = cells.nextSetBit(cell + 1)) {
            final int column = cell / sizeZ;
            final int z = cell - column * sizeZ;
            final int x = column / sizeY;
            final int y = column - x * sizeY;
            alongZ[column] |= 1L << z;
            alongY[z * sizeX + x] |= 1L << y;
            alongX[y * sizeZ + z] |= 1L << x;
        }
        for (int row = 0; row < alongZ.length; ++row) {
            for (long edges = alongZ[row] ^ alongZ[row] << 1; edges != 0L; edges &= edges - 1L) {
                final int at = Long.numberOfTrailingZeros(edges);
                if ((alongZ[row] >>> at & 1L) != 0L) {
                    consumer.consume(Direction.NORTH, row / sizeY, row % sizeY, at);
                } else {
                    consumer.consume(Direction.SOUTH, row / sizeY, row % sizeY, at - 1);
                }
            }
        }
        for (int row = 0; row < alongY.length; ++row) {
            for (long edges = alongY[row] ^ alongY[row] << 1; edges != 0L; edges &= edges - 1L) {
                final int at = Long.numberOfTrailingZeros(edges);
                if ((alongY[row] >>> at & 1L) != 0L) {
                    consumer.consume(Direction.DOWN, row % sizeX, at, row / sizeX);
                } else {
                    consumer.consume(Direction.UP, row % sizeX, at - 1, row / sizeX);
                }
            }
        }
        for (int row = 0; row < alongX.length; ++row) {
            for (long edges = alongX[row] ^ alongX[row] << 1; edges != 0L; edges &= edges - 1L) {
                final int at = Long.numberOfTrailingZeros(edges);
                if ((alongX[row] >>> at & 1L) != 0L) {
                    consumer.consume(Direction.WEST, at, row / sizeZ, row % sizeZ);
                } else {
                    consumer.consume(Direction.EAST, at - 1, row / sizeZ, row % sizeZ);
                }
            }
        }
    }
}
