package weft.worldgen;

import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.SharedConstants;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;

/** Which {@link NoiseStep} a world gets. The choice hangs on the world's RandomState and goes with it. */
public final class NoiseSteps {

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    /** Looks at the settings, the router and the noises of a world and returns null if it does not know all of them. */
    @FunctionalInterface
    public interface Maker {
        @Nullable
        NoiseStep make(NoiseGeneratorSettings settings, RandomState random) throws ReflectiveOperationException;
    }

    /** The first one that answers is taken. */
    private static final List<Maker> MAKERS = List.of(weft.worldgen.compile.CompiledStep::make);

    /** @param step null: Paper's way */
    public record Choice(NoiseGeneratorSettings settings, @Nullable NoiseStep step) {
        @Nullable
        private NoiseStep now() {
            return this.step == null || this.step.on() ? this.step : null;
        }
    }

    private NoiseSteps() {
    }

    /** The step of the world, or null for Paper's way. */
    @Nullable
    public static NoiseStep of(final NoiseGeneratorSettings settings, final RandomState random) {
        Choice choice = random.weft$noiseStep;
        if (choice == null) {
            synchronized (random) {
                choice = random.weft$noiseStep;
                if (choice == null) {
                    random.weft$noiseStep = choice = make(settings, random);
                }
            }
        }
        // a RandomState belongs to one world, but nothing forces a caller to pass the right one
        return choice.settings == settings ? choice.now() : null;
    }

    private static Choice make(final NoiseGeneratorSettings settings, final RandomState random) {
        for (final Maker maker : MAKERS) {
            try {
                final NoiseStep step = maker.make(settings, random);
                if (step != null) {
                    return new Choice(settings, step);
                }
            } catch (final Exception | LinkageError e) {
                LOGGER.error("[weft] {} failed, chunks of this world are generated the usual way", maker, e);
            }
        }
        return new Choice(settings, null);
    }

    /** The step for this chunk, or null: old chunks around it, a chunk of an old world below zero, another height than that of the settings. */
    @Nullable
    public static NoiseStep of(final NoiseGeneratorSettings settings, final RandomState random, final Blender blender, final ChunkAccess chunk) {
        if (blender != Blender.empty() || !(chunk instanceof final ProtoChunk proto) || proto.getBelowZeroRetrogen() != null || chunk instanceof NoiseCheck.Twin || SharedConstants.debugVoidTerrain(chunk.getPos())) {
            return null;
        }
        final NoiseStep step = of(settings, random);
        return step != null && step.fits(chunk, settings.noiseSettings()) ? step : null;
    }

    /** The step for questions about places that have no chunk yet, or null. */
    @Nullable
    public static NoiseStep of(final NoiseGeneratorSettings settings, final RandomState random, final LevelHeightAccessor level) {
        final NoiseStep step = of(settings, random);
        return step != null && level.getMinY() == settings.noiseSettings().minY() && level.getHeight() == settings.noiseSettings().height() ? step : null;
    }

    /** Whether a step may write the sections of the chunk itself. */
    public static boolean isEmpty(final ChunkAccess chunk) {
        for (final LevelChunkSection section : chunk.getSections()) {
            if (!section.weft$plain || !section.hasOnlyAir()) {
                return false;
            }
        }
        return true;
    }
}
