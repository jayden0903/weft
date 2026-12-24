package weft.worldgen;

import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

/** A function that does not depend on the height, with its values for the 4 x 4 columns of a chunk known (x << 2 | z). */
public class ColumnValues implements DensityFunction.SimpleFunction {

    private final DensityFunction original;
    private final double[] values;
    private final int quartX;
    private final int quartZ;

    protected ColumnValues(final DensityFunction original, final double[] values, final int quartX, final int quartZ) {
        this.original = original;
        this.values = values;
        this.quartX = quartX;
        this.quartZ = quartZ;
    }

    /** @param column x << 2 | z */
    protected double value(final int column) {
        return this.values[column];
    }

    public final boolean covers(final int quartX, final int quartZ) {
        return quartX == this.quartX && quartZ == this.quartZ;
    }

    @Override
    public double compute(final DensityFunction.FunctionContext context) {
        final int x = (context.blockX() >> 2) - this.quartX;
        final int z = (context.blockZ() >> 2) - this.quartZ;
        return (x | z) >= 0 && x < 4 && z < 4 ? this.value(x << 2 | z) : this.original.compute(context);
    }

    @Override
    public double minValue() {
        return this.original.minValue();
    }

    @Override
    public double maxValue() {
        return this.original.maxValue();
    }

    @Override
    public KeyDispatchDataCodec<? extends DensityFunction> codec() {
        return this.original.codec();
    }
}
