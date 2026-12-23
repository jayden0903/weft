package weft.entity;

import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.ai.StateFacts;

/**
 * Proves from the fluid masks of the chunk sections that there is no fluid somewhere, without reading a block.
 * {@code false} proves nothing: the caller then runs the original code.
 */
public final class Fluids {

    public static final Switch SWITCH = Switch.of("fluidmask", true);

    /** The own height of a water source. */
    static final float WATER_HEIGHT = 8 / 9.0F;

    private Fluids() {
    }

    /**
     * The height that {@link Entity#updateFluidHeightAndDoFluidPushing} finds for water if all fluids in the box are still water
     * that does not push the entity, -1.0 if it finds none, NaN if that is not known.
     */
    public static double stillWater(final Entity entity) {
        final AABB box = entity.getBoundingBox().deflate(1.0E-3);
        final int minX = Mth.floor(box.minX);
        final int minY = Mth.floor(box.minY);
        final int minZ = Mth.floor(box.minZ);
        final int maxX = Mth.ceil(box.maxX) - 1;
        final int maxY = Mth.ceil(box.maxY) - 1;
        final int maxZ = Mth.ceil(box.maxZ) - 1;
        final double height = Surroundings.waterHeight(entity, box.minY, minX, minY, minZ, maxX, maxY, maxZ);
        return height < 0.0 || !entity.isPushedByFluid() || Surroundings.isCalm(entity, minX, minY, minZ, maxX, maxY, maxZ) ? height : Double.NaN;
    }

    /** What a search for fluids would find if it is what the last one found: 1 for water, 0 for no fluid, no push. Otherwise -1. */
    public static int known(final Entity entity) {
        final int facts = Surroundings.facts(entity);
        if ((facts & Surroundings.FLUIDS) == 0) {
            return -1;
        }
        if ((facts & Surroundings.WET) == 0) {
            return 0;
        }
        return (facts & Surroundings.NO_FLOW) != 0 || !entity.isPushedByFluid() ? 1 : -1;
    }

    /** Does what {@code Entity.updateFluidOnEyes} does with {@code fluidOnEyes} for an entity without a vehicle. True: it may have changed. */
    public static boolean updateEyes(final Entity entity, final Set<TagKey<Fluid>> fluidOnEyes) {
        final boolean known = Surroundings.knows(entity, Surroundings.EYES);
        if (known && !Weft.VERIFY) {
            return false;
        }
        final Set<TagKey<Fluid>> last = known ? Set.copyOf(fluidOnEyes) : null;
        final double eyeY = entity.getEyeY();
        final BlockPos pos = BlockPos.containing(entity.getX(), eyeY, entity.getZ());
        final int observed = Surroundings.observe(entity, pos.getX(), pos.getY(), pos.getZ(), pos.getX(), pos.getY() + 1, pos.getZ());
        FluidState touching = Surroundings.fluidAt(entity, pos.getX(), pos.getY(), pos.getZ(), eyeY);
        if (touching == null || Weft.VERIFY) {
            final FluidState state = entity.weft$blockState(pos).getFluidState();
            final FluidState original = !state.isEmpty() && pos.getY() + state.getHeight(entity.level(), pos) > eyeY ? state : net.minecraft.world.level.material.Fluids.EMPTY.defaultFluidState();
            if (Weft.VERIFY) Verify.check("fluid.eye", touching == null || touching.getType() == original.getType(), entity::toString);
            touching = original;
        }
        final Surroundings area = entity.weft$surroundings;
        boolean changed = false;
        if (area == null || area.eyes == null || area.eyes.getType() != touching.getType() || area.eyesGeneration != StateFacts.tagGeneration()) {
            fluidOnEyes.clear();
            if (!touching.isEmpty()) {
                touching.getTags().forEach(fluidOnEyes::add);
            }
            changed = true;
            if (area != null) {
                area.eyes = touching;
                area.eyesGeneration = StateFacts.tagGeneration();
            }
        } else if (Weft.VERIFY) {
            Verify.check("fluid.eyes", fluidOnEyes.equals(touching.isEmpty() ? Set.of() : touching.getTags().collect(Collectors.toSet())), entity::toString);
        }
        Surroundings.remember(entity, observed, Surroundings.EYES);
        if (last != null) {
            Verify.check("fluid.eyes", last.equals(fluidOnEyes), entity::toString);
        }
        return changed;
    }

    /** To be called before a search, gives a value for {@link #remember}. */
    public static int observe(final Entity entity) {
        final AABB box = entity.getBoundingBox();
        return Surroundings.observe(entity, Mth.floor(box.minX) - 1, Mth.floor(box.minY) - 1, Mth.floor(box.minZ) - 1, Mth.floor(box.maxX) + 1, Mth.floor(box.maxY) + 1, Mth.floor(box.maxZ) + 1);
    }

    /** {@code Entity.fluidHeight} is up to date, {@link #isDry} was true. */
    public static void rememberDry(final Entity entity) {
        if (Surroundings.knows(entity, Surroundings.DRY)) {
            Surroundings.remember(entity, Surroundings.FLUIDS);
        }
    }

    /** {@code Entity.fluidHeight} is up to date. The search has found no lava, and it has not pushed the entity. */
    public static void remember(final Entity entity, final int observed) {
        Surroundings.remember(entity, observed, Surroundings.FLUIDS | (entity.isInWater() ? Surroundings.WET : 0) | (entity.isPushedByFluid() ? Surroundings.NO_FLOW : 0));
    }

    /**
     * True if {@link Entity#touchingUnloadedChunk()} is false and {@link Entity#updateFluidHeightAndDoFluidPushing} would
     * only read blocks without a fluid.
     */
    public static boolean isDry(final Entity entity) {
        // isPushedByFluid() and the two methods above are not called any more, a plugin may have its own
        if (!entity.weft$classInfo.serverClass() || !(entity.level() instanceof ServerLevel level)) {
            return false;
        }
        final boolean known = Surroundings.SWITCH.on() && Surroundings.knows(entity, Surroundings.DRY);
        if (known && !Weft.VERIFY) {
            return true;
        }
        final AABB box = entity.getBoundingBox();
        // the blocks of box.deflate(1.0E-3), whose constructor swaps the sides of a box that is smaller than that
        final int minX = Mth.floor(Math.min(box.minX + 1.0E-3, box.maxX - 1.0E-3));
        final int minY = Mth.floor(Math.min(box.minY + 1.0E-3, box.maxY - 1.0E-3));
        final int minZ = Mth.floor(Math.min(box.minZ + 1.0E-3, box.maxZ - 1.0E-3));
        final int maxX = Mth.ceil(Math.max(box.minX + 1.0E-3, box.maxX - 1.0E-3)) - 1;
        final int maxY = Mth.ceil(Math.max(box.minY + 1.0E-3, box.maxY - 1.0E-3)) - 1;
        final int maxZ = Mth.ceil(Math.max(box.minZ + 1.0E-3, box.maxZ - 1.0E-3)) - 1;

        final int dryness = Surroundings.SWITCH.on() ? Surroundings.dryness(entity, minX, minY, minZ, maxX, maxY, maxZ) : 0;
        if (known) Verify.check("fluid.stilldry", dryness > 0, entity::toString);
        if (dryness > 0) {
            Surroundings.remember(entity, Surroundings.DRY);
        } else if (dryness < 0 || !isDry(level, box, minX, minY, minZ, maxX, maxY, maxZ)) {
            return false;
        }
        if (Weft.VERIFY) {
            final AABB inner = box.deflate(1.0E-3);
            Verify.check("fluid.dry", !entity.touchingUnloadedChunk()
                && BlockPos.betweenClosedStream(Mth.floor(inner.minX), Mth.floor(inner.minY), Mth.floor(inner.minZ), Mth.ceil(inner.maxX) - 1, Mth.ceil(inner.maxY) - 1, Mth.ceil(inner.maxZ) - 1)
                    .allMatch(pos -> level.getFluidState(pos).isEmpty()), entity::toString);
        }
        return true;
    }

    private static boolean isDry(final ServerLevel level, final AABB box, final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ) {
        // the chunks of box.inflate(1.0), they have to be loaded
        final int minChunkX = Mth.floor(box.minX - 1.0) >> 4;
        final int minChunkZ = Mth.floor(box.minZ - 1.0) >> 4;
        final int maxChunkX = Mth.ceil(box.maxX + 1.0) >> 4;
        final int maxChunkZ = Mth.ceil(box.maxZ + 1.0) >> 4;

        for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; ++chunkZ) {
            for (int chunkX = minChunkX; chunkX <= maxChunkX; ++chunkX) {
                final LevelChunk chunk = level.weft$chunk(chunkX, chunkZ);
                if (chunk == null) {
                    return false;
                }
                final int fromX = Math.max(minX - (chunkX << 4), 0);
                final int fromZ = Math.max(minZ - (chunkZ << 4), 0);
                final int toX = Math.min(maxX - (chunkX << 4), 15);
                final int toZ = Math.min(maxZ - (chunkZ << 4), 15);
                if (fromX <= toX && fromZ <= toZ && !isDry(level, chunk, fromX, minY, fromZ, toX, maxY, toZ)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** x and z are local to the chunk, y is not. */
    private static boolean isDry(final ServerLevel level, final LevelChunk chunk, final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ) {
        final LevelChunkSection[] sections = chunk.getSections();
        final int minSection = level.getMinSectionY();
        final int first = Math.max((minY >> 4) - minSection, 0);
        final int last = Math.min((maxY >> 4) - minSection, sections.length - 1);
        for (int index = first; index <= last; ++index) {
            final LevelChunkSection section = sections[index];
            if (section.hasOnlyAir()) {
                continue;
            }
            final long fluid = section.weft$fluidCells();
            if (fluid != 0L) {
                final int sectionY = (index + minSection) << 4;
                if ((fluid & cells(minX, Math.max(minY - sectionY, 0), minZ, maxX, Math.min(maxY - sectionY, 15), maxZ)) != 0L) {
                    return false;
                }
            }
        }
        return true;
    }

    /** The bits of {@link weft.world.CellMasks#bit(int, int, int)} for all blocks of a box, coordinates 0..15. */
    static long cells(final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ) {
        final int fromX = minX >> 2;
        final int fromY = minY >> 2;
        final int fromZ = minZ >> 2;
        final long x = (0b1111L >>> (3 - ((maxX >> 2) - fromX))) << fromX;
        final long z = (0x1111L >>> (4 * (3 - ((maxZ >> 2) - fromZ)))) << (4 * fromZ);
        final long y = (0x0001_0001_0001_0001L >>> (16 * (3 - ((maxY >> 2) - fromY)))) << (16 * fromY);
        return x * z * y; // the factors have no overlapping digits, so there are no carries
    }
}
