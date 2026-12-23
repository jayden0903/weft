package weft.entity;

import ca.spottedleaf.moonrise.patches.starlight.light.StarLightInterface;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.LevelChunk;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * {@link Entity#getLightLevelDependentMagicValue()}, which every monster asks every tick, with one chunk lookup instead of two:
 * Paper finds the chunk among the full chunks and then again through its chunk holder.
 *
 * <p>With {@link #KEEP} an entity remembers the two light levels of the block that its eyes are in, together with its
 * {@link Surroundings}: most monsters stand still, and light changes rarely. The nibble arrays report their changes by
 * number, from the light threads too.</p>
 */
public final class EntityLight {

    public static final Switch SWITCH = Switch.of("entitylight", true);

    public static final Switch KEEP = Switch.of("keeplight", true);

    /** A counter for the changes of every nibble array. Some share one. */
    private static final int[] STAMPS = new int[1 << 12];
    private static final VarHandle STAMP = MethodHandles.arrayElementVarHandle(int[].class);
    private static final AtomicInteger NEXT_SLOT = new AtomicInteger();

    private EntityLight() {
    }

    public static int nextSlot() {
        return NEXT_SLOT.getAndIncrement() & STAMPS.length - 1;
    }

    /** The visible data of the nibble array with this number has changed. */
    public static void changed(final int slot) {
        STAMP.getAndAdd(STAMPS, slot, 1);
    }

    static int stamp(final int slot) {
        return (int)STAMP.getAcquire(STAMPS, slot);
    }

    public static float magicValue(final ServerLevel level, final Entity entity) {
        final BlockPos pos = BlockPos.containing(entity.getX(), entity.getEyeY(), entity.getZ());
        final boolean keep = KEEP.on() && Surroundings.SWITCH.on();
        int light = keep ? Surroundings.light(entity, pos) : -1;
        final LevelChunk chunk = light < 0 || Weft.VERIFY ? level.weft$chunk(entity.getBlockX() >> 4, entity.getBlockZ() >> 4) : null;
        if (light < 0 && keep && chunk != null) {
            light = Surroundings.readLight(entity, pos, level, chunk);
        }
        final float value;
        if (light >= 0) {
            final int sky = (light >> 4) - level.getSkyDarken();
            value = magicValue(level, Math.max(sky, light & 15));
        } else {
            value = chunk == null ? 0.0F : magicValue(level, maxLocalRawBrightness(level, chunk, pos));
        }
        if (Weft.VERIFY) {
            final float original = level.hasChunkAt(entity.getBlockX(), entity.getBlockZ()) ? level.getLightLevelDependentMagicValue(pos) : 0.0F;
            Verify.check("light.value", Float.floatToRawIntBits(original) == Float.floatToRawIntBits(value), () -> original + " and " + value + " at " + pos);
            Verify.check("light.chunk", chunk == null || chunk == level.moonrise$getAnyChunkIfLoaded(entity.getBlockX() >> 4, entity.getBlockZ() >> 4), pos::toString);
            return original;
        }
        return value;
    }

    /** {@code LevelReader.getLightLevelDependentMagicValue} */
    private static float magicValue(final ServerLevel level, final int brightness) {
        final float f = brightness / 15.0F;
        final float f1 = f / (4.0F - 3.0F * f);
        return Mth.lerp(level.dimensionType().ambientLight(), f1, 1.0F);
    }

    /** {@code LevelReader.getMaxLocalRawBrightness} and {@code StarLightInterface.getRawBrightness} */
    private static int maxLocalRawBrightness(final ServerLevel level, final LevelChunk chunk, final BlockPos pos) {
        if (pos.getX() < -30000000 || pos.getZ() < -30000000 || pos.getX() >= 30000000 || pos.getZ() >= 30000000) {
            return 15;
        }
        final StarLightInterface light = level.getLightEngine().starlight$getLightEngine();
        final int sky = light.getSkyLightValue(pos, chunk) - level.getSkyDarken();
        return sky == 15 ? 15 : Math.max(sky, light.getBlockLightValue(pos, chunk));
    }
}
