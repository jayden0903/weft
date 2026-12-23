package weft.area;

import java.util.function.IntToLongFunction;
import net.minecraft.server.MinecraftServer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TeamGainTest {

    /** Ticks in which a trial went on, of {@code ticks}. The team is three times as fast. */
    private static int trials(final TeamGain gain, final int ticks, final IntToLongFunction cost) {
        int trials = 0;
        for (int i = 0; i < ticks; ++i) {
            ++MinecraftServer.currentTick;
            final long alone = cost.applyAsLong(MinecraftServer.currentTick);
            gain.next(alone);
            if (gain.isTrial()) {
                ++trials;
                final boolean team = gain.wantsTeam();
                gain.measured(team, team ? alone / 3 : alone);
            }
        }
        return trials;
    }

    /** One tick in twenty is five times as dear, the others differ by a factor of two. */
    private static long uneven(final int tick) {
        return tick % 20 == 0 ? 10_000_000L : 2_000_000L + tick % 20 * 100_000L;
    }

    @Test
    void unevenTicksAreNoReasonForATrial() {
        final int before = MinecraftServer.currentTick;
        try {
            final TeamGain gain = new TeamGain();
            assertEquals(40, trials(gain, 40, TeamGainTest::uneven));
            assertEquals(3.0, gain.expected(), 0.01);
            assertEquals(0, trials(gain, 500, TeamGainTest::uneven));
        } finally {
            MinecraftServer.currentTick = before;
        }
    }

    @Test
    void anotherCostIsAReason() {
        final int before = MinecraftServer.currentTick;
        try {
            final TeamGain gain = new TeamGain();
            trials(gain, 40, TeamGainTest::uneven);
            assertTrue(trials(gain, 60, tick -> 2 * uneven(tick)) > 0);
        } finally {
            MinecraftServer.currentTick = before;
        }
    }
}
