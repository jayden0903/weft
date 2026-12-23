package weft.entity;

import net.minecraft.util.RandomSource;

/**
 * Where a random generator stands: its value, and the second number of the last pair if only one was used so far (a normal
 * distribution gives two at a time). See {@link net.minecraft.world.entity.Entity#weft$randomState}.
 *
 * @param generator whose state this is
 */
public record RandomState(RandomSource generator, long value, boolean hasGaussian, double gaussian) {

    /** Whether both generators give the same numbers from here on. */
    public boolean isSame(final RandomState other) {
        return this.value == other.value && this.hasGaussian == other.hasGaussian && this.gaussian == other.gaussian;
    }
}
