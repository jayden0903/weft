package weft.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.util.random.WeightedRandom;
import net.minecraft.world.entity.ai.behavior.LongJumpToRandomPos;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link JumpSites} draws what {@link WeightedRandom} draws from a plain list, with the same random numbers. */
class JumpSitesTest {

    @Test
    void sameDraws() {
        for (int count = 1; count < 1400; count += 1 + count / 3) {
            final List<LongJumpToRandomPos.PossibleJump> paper = new ArrayList<>();
            final java.util.Random weights = new java.util.Random(count);
            for (int i = 0; i < count; ++i) {
                paper.add(new LongJumpToRandomPos.PossibleJump(new BlockPos(i, 0, 0), weights.nextInt(75))); // a weight of 0 is never drawn
            }
            final JumpSites sites = assertInstanceOf(JumpSites.class, JumpSites.of(paper));
            final LegacyRandomSource first = new LegacyRandomSource(count);
            final LegacyRandomSource second = new LegacyRandomSource(count);
            while (true) {
                final Optional<LongJumpToRandomPos.PossibleJump> expected = WeightedRandom.getRandomItem(first, paper);
                assertSame(expected.orElse(null), sites.take(second).orElse(null));
                if (expected.isEmpty()) {
                    break;
                }
                paper.remove(expected.get());
                assertEquals(paper.size(), sites.size());
                if (paper.size() % 100 == 1) {
                    assertEquals(paper, new ArrayList<>(sites));
                }
            }
            assertTrue(paper.stream().allMatch(site -> site.getWeight().asInt() == 0));
            assertEquals(first.nextLong(), second.nextLong());
        }
    }
}
