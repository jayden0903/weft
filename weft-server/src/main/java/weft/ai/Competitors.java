package weft.ai;

import java.util.List;
import net.minecraft.core.GlobalPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import weft.Verify;
import weft.Weft;
import weft.area.Gate;

/**
 * Whether another villager in a villager's list of neighbours has the same job site. {@code PoiCompetitorScan} asks that
 * every tick, 40,000 questions for 200 villagers in one hall, and the answer is nearly always no.
 *
 * <p>A "no" stays right until some brain gets a job site ({@link Brain#weft$jobSites}) or the villager gets another list
 * or job site (the brain drops its {@link CleanScan}). Losing a job site, dying and changing the profession only remove
 * competitors.</p>
 */
public final class Competitors {

    /** Nobody in the list had the job site. {@code size} finds most changes a plugin makes to the list itself. */
    public record CleanScan(int jobSites, int size) {
    }

    private Competitors() {
    }

    /** True only if the loop in {@code PoiCompetitorScan} would find nobody. */
    public static boolean none(final Villager villager, final GlobalPos jobSite, final List<LivingEntity> neighbours) {
        if (Brain.weft$mapEscaped || !villager.weft$classInfo.serverClass()) {
            return false;
        }
        final Brain<?> brain = villager.getBrain();
        final int jobSites = Brain.weft$jobSites.get();
        final CleanScan last = brain.weft$cleanScan;
        if (last != null && last.jobSites == jobSites && last.size == neighbours.size()) {
            if (Weft.VERIFY) {
                Verify.check("poi.competitor", scan(villager, jobSite, neighbours), () -> villager + " shares " + jobSite);
            }
            return true;
        }
        if (!scan(villager, jobSite, neighbours)) {
            return false;
        }
        brain.weft$cleanScan = new CleanScan(jobSites, neighbours.size());
        return true;
    }

    private static boolean scan(final Villager villager, final GlobalPos jobSite, final List<LivingEntity> neighbours) {
        for (final LivingEntity other : neighbours) {
            if (other != villager && other instanceof final Villager otherVillager && Gate.looksAt(other)
                && (!other.weft$classInfo.serverClass() || !otherVillager.getBrain().weft$serverClass
                    || otherVillager.getBrain().isMemoryValue(MemoryModuleType.JOB_SITE, jobSite))) {
                return false;
            }
        }
        return true;
    }
}
