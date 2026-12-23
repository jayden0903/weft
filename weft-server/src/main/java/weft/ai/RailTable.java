package weft.ai;

import com.mojang.datafixers.util.Pair;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.Vec3;

/** Where the two exits of each rail shape are, in half blocks from the middle of the rail, by {@link RailShape#ordinal()}. */
public final class RailTable {

    private static final int VALUES = 6;
    /** x, y and z of the first exit, then of the second. */
    private static final double[] EXITS = new double[RailShape.values().length * VALUES];

    static {
        for (final RailShape shape : RailShape.values()) {
            final Pair<Vec3i, Vec3i> exits = AbstractMinecart.exits(shape);
            int index = shape.ordinal() * VALUES;
            for (final Vec3i exit : new Vec3i[] {exits.getFirst(), exits.getSecond()}) {
                EXITS[index++] = exit.getX() * 0.5;
                EXITS[index++] = exit.getY() * 0.5;
                EXITS[index++] = exit.getZ() * 0.5;
            }
        }
    }

    private RailTable() {
    }

    /** {@code OldMinecartBehavior.getPos}: the point of the track next to the position, or null without a rail. */
    @Nullable
    public static Vec3 pos(final Level level, final double x, final double y, final double z) {
        final int blockX = Mth.floor(x);
        int blockY = Mth.floor(y);
        final int blockZ = Mth.floor(z);
        BlockState state = level.getBlockState(new BlockPos(blockX, blockY - 1, blockZ));
        StateFacts facts = StateFacts.of(state);
        if ((facts.interest() & SectionInterest.RAILS) != 0L) {
            --blockY;
        } else {
            state = level.getBlockState(new BlockPos(blockX, blockY, blockZ));
            facts = StateFacts.of(state);
        }
        if (!facts.rail()) {
            return null;
        }
        final int exits = facts.railShape() * VALUES;
        final double x1 = blockX + 0.5 + EXITS[exits];
        final double y1 = blockY + 0.0625 + EXITS[exits + 1];
        final double z1 = blockZ + 0.5 + EXITS[exits + 2];
        final double dx = blockX + 0.5 + EXITS[exits + 3] - x1;
        final double dy = (blockY + 0.0625 + EXITS[exits + 4] - y1) * 2.0;
        final double dz = blockZ + 0.5 + EXITS[exits + 5] - z1;
        final double along;
        if (dx == 0.0) {
            along = z - blockZ;
        } else if (dz == 0.0) {
            along = x - blockX;
        } else {
            along = ((x - x1) * dx + (z - z1) * dz) * 2.0;
        }
        double height = y1 + dy * along;
        if (dy < 0.0) {
            height++;
        } else if (dy > 0.0) {
            height += 0.5;
        }
        return new Vec3(x1 + dx * along, height, z1 + dz * along);
    }
}
