package weft.entity;

import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.level.ChunkSystemLevel;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.phys.AABB;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.area.Gate;

/**
 * What a goal that searches for one class again and again remembers: in these chunks was nobody, not even one that the search
 * would leave out. That is the usual answer (zombies look for villagers, creepers for cats), and it holds until one of the regions in which these chunks are
 * counts an arrival, see {@link RegionCounts}, or until the mob needs other chunks.
 *
 * <p>State of the goal, a cache that is right for its key: the class, the chunks and the numbers of arrivals. Holds no entity.</p>
 */
public final class Absence {

    public static final Switch SWITCH = Switch.of("goalsearch", true);

    /** Whether a goal searches where {@link NearestAttackableTargetGoal} does. */
    private static final ClassValue<Boolean> USUAL_AREA = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            return ClassInfo.declaredBy(type, NearestAttackableTargetGoal.class, "getTargetSearchArea", double.class);
        }
    };

    private final Mob mob;
    private final Class<? extends Entity> type;
    /** Of the region with the first chunk, null at first. Nearly always all chunks are in it. */
    @Nullable
    private RegionCounts.Count arrivals;
    private long since;
    /** The other regions, or null if there are none. */
    @Nullable
    private Others others;
    /** The box of the mob in the last search with an answer, and how far around it was searched. Boxes do not change: a mob that has not moved has the same one. */
    @Nullable
    private AABB box;
    private double range;
    // the chunks, none at first
    private int minX = 1;
    private int minZ = 1;
    private int maxX;
    private int maxZ;

    /** Up to three more regions, and whether some region does not exist: it counts nothing, but the level counts how many it has made. */
    private static final class Others {
        final RegionCounts.Count[] counts;
        final Arrivals level; // null if all exist
        long since;

        Others(final RegionCounts.Count[] counts, @Nullable final Arrivals level) {
            this.counts = counts;
            this.level = level;
        }

        long now() {
            long sum = this.level == null ? 0L : this.level.regions;
            for (final RegionCounts.Count count : this.counts) {
                sum += count.arrivals;
            }
            return sum;
        }
    }

    private static final RegionCounts.Count[] NONE = {};
    /** For a first region that does not exist. */
    private static final RegionCounts.Count NO_REGION = new RegionCounts.Count(Entity.class, 0);

    /** @param mob it never changes its level */
    public Absence(final Mob mob, final Class<? extends Entity> type) {
        this.mob = mob;
        this.type = type;
    }

    public static boolean hasUsualArea(final NearestAttackableTargetGoal<?> goal) {
        return USUAL_AREA.get(goal.getClass());
    }

    /**
     * Whether {@code getEntitiesOfClass} finds nobody in any case. False: it has to search.
     *
     * @param range the search is always in the box of the mob inflated by this distance
     * @param high  the same upwards and downwards
     */
    public boolean isCertain(final double range, final double high) {
        final AABB box = this.mob.getBoundingBox();
        if (box == this.box && range == this.range && this.arrivals.arrivals == this.since && (this.others == null || this.others.now() == this.others.since) && isOn()) {
            // the usual case reads nothing but the goal and the mob
            Gate.asked(box, range, high);
            if (Weft.VERIFY) {
                this.verify(box.inflate(range, high, range));
            }
            return true;
        }
        if (!this.isCertain(box.inflate(range, high, range))) {
            return false;
        }
        this.box = box;
        this.range = range;
        return true;
    }

    private static boolean isOn() {
        return SWITCH.on() && RegionCounts.CHUNKS.on() && RegionCounts.SWITCH.on() && TickThread.isTickThread();
    }

    private void verify(final AABB area) {
        final int found = this.mob.level().getEntitiesOfClass(this.type, area, entity -> true).size();
        Verify.check("goalsearch.nobody", found == 0, () -> this.mob + " found " + found + " of " + this.type);
    }

    /** The same for any box. */
    public boolean isCertain(final AABB box) {
        if (!isOn()) {
            return false;
        }
        // the chunks of EntityLookup.getEntities
        final int minX = Mth.floor(box.minX) - 2 >> 4;
        final int minZ = Mth.floor(box.minZ) - 2 >> 4;
        final int maxX = Mth.floor(box.maxX) + 2 >> 4;
        final int maxZ = Mth.floor(box.maxZ) + 2 >> 4;
        if (this.arrivals == null || this.arrivals.arrivals != this.since || this.others != null && this.others.now() != this.others.since
            || minX < this.minX || minZ < this.minZ || maxX > this.maxX || maxZ > this.maxZ) {
            final EntityLookup lookup = ((ChunkSystemLevel) this.mob.level()).moonrise$getEntityLookup();
            if (!this.look(lookup, minX, minZ, maxX, maxZ, weft.state.Shared.isShared())) {
                return false;
            }
            this.minX = minX;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxZ = maxZ;
        }
        Gate.asked(box);
        if (Weft.VERIFY) {
            this.verify(box);
        }
        return true;
    }

    /** @param shared others can change these lists at the same time */
    private boolean look(final EntityLookup lookup, final int minX, final int minZ, final int maxX, final int maxZ, final boolean shared) {
        // The numbers before the look: on another thread somebody may arrive in between
        final int moves = shared ? lookup.weft$movesBefore() : 0;
        RegionCounts.Count first = null;
        List<RegionCounts.Count> more = null;
        boolean missing = false;
        for (int regionZ = minZ >> 5; regionZ <= maxZ >> 5; ++regionZ) {
            for (int regionX = minX >> 5; regionX <= maxX >> 5; ++regionX) {
                final EntityLookup.ChunkSlicesRegion region = lookup.getRegion(regionX, regionZ);
                if (region == null) {
                    missing = true;
                    continue;
                }
                final RegionCounts.Count count = region.weft$counts.of(this.type, region.weft$slices());
                if (first == null) {
                    first = count;
                } else {
                    if (more == null) {
                        more = new ArrayList<>(3);
                    }
                    more.add(count);
                }
            }
        }
        first = first == null ? NO_REGION : first;
        final Others others = more == null && !missing ? null : new Others(more == null ? NONE : more.toArray(NONE), missing ? lookup.weft$arrivals : null);
        final long since = first.arrivals;
        if (others != null) {
            others.since = others.now();
        }
        if ((moves & 1) != 0 || !lookup.weft$hasNone(this.type, minX, minZ, maxX, maxZ) || shared && lookup.weft$movesAfter() != moves) {
            return false;
        }
        this.arrivals = first;
        this.since = since;
        this.others = others;
        return true;
    }
}
