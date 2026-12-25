package weft.ai;

import ca.spottedleaf.moonrise.common.misc.Delayed26WayDistancePropagator3D;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.common.util.ThreadUnsafeRandom;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.util.RandomPos;
import weft.Switch;
import weft.Weft;
import weft.state.Shared;
import weft.entity.RandomState;

/**
 * The chunk columns with a section that counts as a village. A monster near a village looks at ten random places around it
 * and wants one inside the village. If no column in reach has any, only the random numbers have to be drawn.
 */
public final class VillageColumns implements Delayed26WayDistancePropagator3D.LevelChangeCallback {

    public static final Switch SWITCH = Switch.of("villagecolumns", true);

    /** {@code ServerLevel.isVillage}: at most one section away from a source, whose level is 7. */
    private static final int VILLAGE_LEVEL = 6;
    private static final int ATTEMPTS = 10;

    /** The number of such sections. */
    private final Long2IntOpenHashMap columns = new Long2IntOpenHashMap();
    /** The same as {@link #columns}, for the other threads while several tick. It is only made again when it is needed. */
    private volatile Long2IntOpenHashMap copy;
    /** Of whoever changes the levels. */
    public Object lock;

    @Override
    public void onLevelUpdate(final long section, final byte oldLevel, final byte newLevel) {
        final int by = (newLevel >= VILLAGE_LEVEL ? 1 : 0) - (oldLevel >= VILLAGE_LEVEL ? 1 : 0);
        if (by != 0) {
            this.copy = null;
            final long column = CoordinateUtils.getChunkKey(CoordinateUtils.getChunkSectionX(section), CoordinateUtils.getChunkSectionZ(section));
            if (this.columns.addTo(column, by) + by == 0) {
                this.columns.remove(column);
            }
        }
    }

    /** A finished table that nobody changes any more. */
    private Long2IntOpenHashMap shared() {
        Long2IntOpenHashMap copy = this.copy;
        if (copy == null) {
            synchronized (this.lock) {
                copy = this.copy;
                if (copy == null) {
                    this.copy = copy = this.columns.clone();
                }
            }
        }
        return copy;
    }

    private boolean hasNoneAround(final double x, final double z, final int distance) {
        final Long2IntOpenHashMap columns = Shared.isShared() ? this.shared() : this.columns;
        final int maxX = Mth.floor(x + distance) >> 4;
        final int maxZ = Mth.floor(z + distance) >> 4;
        for (int chunkX = Mth.floor(x - distance) >> 4; chunkX <= maxX; ++chunkX) {
            for (int chunkZ = Mth.floor(z - distance) >> 4; chunkZ <= maxZ; ++chunkZ) {
                if (columns.containsKey(CoordinateUtils.getChunkKey(chunkX, chunkZ))) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Whether {@code LandRandomPos.getPos(mob, radius, verticalRange, score)} finds nothing because {@code score} rejects every
     * place outside villages. If so, the random numbers of that call have been drawn.
     */
    public boolean findsNothing(final PathfinderMob mob, final int radius, final int verticalRange) {
        if (!SWITCH.on() || !mob.weft$classInfo.serverClass() || !mob.getNavigation().weft$serverClass) {
            return false;
        }
        // a restricted mob moves the place towards the centre of its area
        if (!this.hasNoneAround(mob.getX(), mob.getZ(), mob.hasRestriction() ? radius + radius / 2 : radius)) {
            return false;
        }
        for (int i = 0; i < ATTEMPTS; ++i) {
            RandomPos.generateRandomPosTowardDirection(mob, radius, mob.getRandom(), RandomPos.generateRandomDirection(mob.getRandom(), radius, verticalRange));
        }
        return true;
    }

    /** Only with {@link Weft#VERIFY}: the same on a copy of the random numbers, to compare with what the search does. */
    public Check check(final PathfinderMob mob, final int radius, final int verticalRange) {
        if (!(mob.getRandom() instanceof final ThreadUnsafeRandom random)) {
            return null;
        }
        final long since = weft.entity.ForeignDraws.now();
        final RandomState before = random.weft$state(); // that of the turn, if it has numbers of its own
        final boolean nothing = this.findsNothing(mob, radius, verticalRange);
        final RandomState after = random.weft$state();
        random.weft$restore(before);
        return nothing ? new Check(random, after, since) : null;
    }

    public record Check(ThreadUnsafeRandom random, RandomState after, long since) {
        public void found(final Object place, final PathfinderMob mob) {
            weft.entity.ForeignDraws.check(this.since, "villagecolumns", place == null && this.random.weft$state().isSame(this.after), () -> mob + " found " + place);
        }
    }
}
