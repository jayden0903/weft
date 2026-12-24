package weft.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import net.minecraft.world.level.levelgen.synth.WeftOctaves;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Rows of a noise are the same numbers as those of the game, bit for bit. */
class NoiseRowTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void rowsAreTheGamesNumbers() {
        final Random random = new Random(5L);
        final double[] out = new double[256];
        for (int n = 0; n < 200; ++n) {
            final double[] amplitudes = new double[1 + random.nextInt(8)];
            for (int i = 0; i < amplitudes.length; ++i) {
                amplitudes[i] = i > 0 && random.nextInt(4) == 0 ? 0.0 : random.nextDouble() * 2.0;
            }
            final int first = -10 + random.nextInt(12);
            final NormalNoise noise = NormalNoise.create(n % 3 == 0 ? new LegacyRandomSource(n) : new XoroshiroRandomSource(n), first, amplitudes);
            final WeftOctaves octaves = WeftOctaves.of(noise);
            for (final int range : new int[] {100, 100_000, 30_000_000}) {
                for (int t = 0; t < 20; ++t) {
                    final int x = random.nextInt(2 * range) - range;
                    final int z = random.nextInt(2 * range) - range;
                    final int at = random.nextInt(16) << 4;
                    octaves.row(x, z, out, at);
                    for (int i = 0; i < 16; ++i) {
                        assertEquals(Double.doubleToRawLongBits(noise.getValue(x, 0.0, z + i)), Double.doubleToRawLongBits(out[at + i]));
                    }
                }
            }
        }
    }
}
