package weft.player;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.common.collect.Lists;
import io.netty.buffer.Unpooled;
import java.util.List;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.advancements.AdvancementRequirements;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

class FreshProgressTest {

    private static final List<String> NAMES = List.of("has_the_recipe", "has_stick", "a", "b", "c", "d", "e", "f", "g", "h", "i", "j", "k", "l");

    private static AdvancementProgress progress(final AdvancementRequirements requirements) {
        final AdvancementProgress progress = new AdvancementProgress();
        progress.update(requirements);
        return progress;
    }

    private static byte[] sent(final AdvancementProgress progress) {
        final FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer());
        progress.serializeToNetwork(out);
        final byte[] bytes = new byte[out.readableBytes()];
        out.readBytes(bytes);
        return bytes;
    }

    /** What one player achieves is not achieved by another. */
    @Test
    void playersShareOnlyTheBeginning() {
        final AdvancementRequirements requirements = AdvancementRequirements.allOf(NAMES);
        final AdvancementProgress one = progress(requirements);
        final AdvancementProgress other = progress(AdvancementRequirements.allOf(NAMES));
        final byte[] before = sent(other);
        assertFalse(one.grantProgress("nothing"));
        assertTrue(one.grantProgress("a"));
        assertFalse(one.grantProgress("a"));
        assertTrue(one.hasProgress());
        assertFalse(other.hasProgress());
        assertEquals(List.of("a"), Lists.newArrayList(one.getCompletedCriteria()));
        assertEquals(1.0F / NAMES.size(), one.getPercent());
        other.getCriterion("b").grant(); // a plugin
        assertTrue(other.hasProgress());
        assertFalse(progress(requirements).hasProgress());
        assertNotNull(progress(requirements).getCriterion("b"));
        assertTrue(one.revokeProgress("a"));
        assertTrue(other.revokeProgress("b"));
        org.junit.jupiter.api.Assertions.assertArrayEquals(before, sent(one)); // the same order too
        org.junit.jupiter.api.Assertions.assertArrayEquals(before, sent(other));
    }

    /** Advancements were loaded again and have other criteria. */
    @Test
    void otherRequirements() {
        final AdvancementProgress progress = progress(AdvancementRequirements.allOf(List.of("a", "b")));
        progress.update(AdvancementRequirements.allOf(List.of("b", "c")));
        assertEquals(java.util.Set.of("b", "c"), java.util.Set.copyOf(Lists.newArrayList(progress.getRemainingCriteria())));
        progress.grantProgress("c");
        progress.update(AdvancementRequirements.allOf(List.of("c", "d")));
        assertEquals(List.of("c"), Lists.newArrayList(progress.getCompletedCriteria()));
        assertEquals(List.of("d"), Lists.newArrayList(progress.getRemainingCriteria()));
        assertFalse(progress(AdvancementRequirements.EMPTY).isDone());
    }
}
