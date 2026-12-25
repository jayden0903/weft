package weft.player;

import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.advancements.AdvancementRequirements;
import net.minecraft.advancements.CriterionProgress;
import weft.Switch;
import weft.Verify;

/**
 * Every player has a progress for every advancement, and there is one for each recipe, 1,400 in all. For nearly all of them it says that nothing has been achieved yet. Paper makes a map for each
 * of them when a player joins, half a megabyte for every player. Here players share these maps, one for each kind of requirement, and a progress gets its own when the first criterion is granted
 * or a plugin asks for an object that it could change.
 */
public final class FreshProgress {

    public static final Switch SWITCH = Switch.of("freshprogress", true);

    /** More than a server has. A plugin may make new advancements all the time. */
    private static final int MOST = 8192;

    /** Nobody writes into these maps or into what they hold. */
    private static final ConcurrentHashMap<AdvancementRequirements, Map<String, CriterionProgress>> KNOWN = new ConcurrentHashMap<>();

    private FreshProgress() {
    }

    public static Map<String, CriterionProgress> of(final AdvancementRequirements requirements) {
        final Map<String, CriterionProgress> known = KNOWN.get(requirements);
        if (known != null) {
            return known;
        }
        if (KNOWN.size() >= MOST) {
            KNOWN.clear();
        }
        return KNOWN.computeIfAbsent(requirements, AdvancementProgress::weft$fresh);
    }

    /** The advancements were loaded again. Whoever has one of the maps keeps it. */
    public static void forget() {
        KNOWN.clear();
    }

    /** Verify mode: whether the map is still what a progress of its own would begin with, in the same order. */
    public static void verify(final AdvancementRequirements requirements, final Map<String, CriterionProgress> shared) {
        final Map<String, CriterionProgress> expected = AdvancementProgress.weft$fresh(requirements);
        Verify.check("freshprogress", new ArrayList<>(expected.keySet()).equals(new ArrayList<>(shared.keySet())) && shared.values().stream().noneMatch(CriterionProgress::isDone),
            () -> shared + " instead of " + expected);
    }
}
