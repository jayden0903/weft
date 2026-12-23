package weft.entity;

import ca.spottedleaf.moonrise.common.PlatformHooks;
import ca.spottedleaf.moonrise.common.util.WorldUtil;
import ca.spottedleaf.moonrise.patches.chunk_system.level.ChunkSystemLevel;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import weft.MainEpoch;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The entities that one entity pushes, for {@code LivingEntity.pushEntities}. Two differences to one search with a
 * predicate, both without an effect on the result:
 * <ul>
 * <li>The boxes are tested first. Most mobs touch nobody, then teams and game rules do not matter.</li>
 * <li>The predicate only runs until enough entities have passed to decide everything. In a packed farm every animal
 * touches hundreds of others, but pushes at most {@code max-entity-collisions} of them.</li>
 * </ul>
 * The order is the one of the search.
 *
 * <p>A player looks around again right after this, for what he picks up or touches, in a box that is larger by one block. Both
 * searches ask the same entities for their boxes, so for a player the first one uses the larger box and keeps what it found.</p>
 */
public final class PushScan {

    public static final Switch SWITCH = Switch.of("push", true);
    /** Off: neither the town with 100 players nor the lobby with 200 became measurably faster. */
    private static final Switch TOUCH = Switch.of("onesearch", false);

    // new lists every time: a list that is kept lives in the old generation, where every write of a reference costs a barrier
    private final List<Entity> touching;
    private final List<Entity> passed = new ArrayList<>();
    private int next;
    private int nonPassengers;

    // for the second search of a player, until something may have moved, come or gone
    @Nullable
    private List<Entity> near;
    private AABB box;
    private int epoch;

    private PushScan(final List<Entity> touching) {
        this.touching = touching;
    }

    /** Everybody whose box intersects the one of the entity, or null if there is nobody. */
    @Nullable
    public static PushScan of(final ServerLevel level, final Entity entity) {
        if (Crowd.SWITCH.on() && entity.weft$crowd != null && entity.weft$crowd.isAlone(entity) && level.dragonParts().isEmpty()) {
            return null;
        }
        if (entity instanceof final Player player && TOUCH.on() && !player.isPassenger() && level.dragonParts().isEmpty()) {
            return ofPlayer(level, player);
        }
        final List<Entity> touching = new ArrayList<>();
        ((ChunkSystemLevel)level).moonrise$getEntityLookup().getEntities(entity, entity.getBoundingBox(), touching, null);
        PlatformHooks.get().addToGetEntities(level, entity, entity.getBoundingBox(), null, touching);
        return touching.isEmpty() ? null : new PushScan(touching);
    }

    private static PushScan ofPlayer(final ServerLevel level, final Player player) {
        final AABB box = player.getBoundingBox();
        final List<Entity> near = new ArrayList<>();
        ((ChunkSystemLevel)level).moonrise$getEntityLookup().getEntities(player, touchBox(box), near, null);
        // The smaller search finds large entities only from the chunk sections that are near enough.
        final int minX = Mth.floor(box.minX) - 2 >> 4;
        final int minZ = Mth.floor(box.minZ) - 2 >> 4;
        final int maxX = Mth.floor(box.maxX) + 2 >> 4;
        final int maxZ = Mth.floor(box.maxZ) + 2 >> 4;
        final int lowest = WorldUtil.getMinSection(level);
        final int highest = WorldUtil.getMaxSection(level);
        final int minY = Mth.clamp(Mth.floor(box.minY - 2.0) >> 4, lowest, highest);
        final int maxY = Mth.clamp(Mth.floor(box.maxY + 2.0) >> 4, lowest, highest);
        final List<Entity> touching = new ArrayList<>();
        for (int i = 0, size = near.size(); i < size; ++i) {
            final Entity entity = near.get(i);
            if (entity.getBoundingBox().intersects(box)) {
                final int x = entity.moonrise$getSectionX();
                final int y = entity.moonrise$getSectionY();
                final int z = entity.moonrise$getSectionZ();
                if (x >= minX && x <= maxX && z >= minZ && z <= maxZ && y >= minY && y <= maxY) {
                    touching.add(entity);
                }
            }
        }
        final PushScan scan = new PushScan(touching); // also if nobody touches: it is kept for the second search
        scan.near = near;
        scan.box = box;
        scan.epoch = MainEpoch.now();
        player.weft$near = scan;
        return touching.isEmpty() ? null : scan;
    }

    /** Where a player who is not riding picks up and touches things. */
    private static AABB touchBox(final AABB box) {
        return box.inflate(1.0, 0.5, 1.0);
    }

    /** Something has happened that can have moved, added or removed an entity. */
    public void outdated() {
        this.near = null;
    }

    /**
     * The entities for the second search of the player.
     *
     * @param scan what the first search left, or null
     */
    public static List<Entity> touchedBy(final Player player, final AABB box, @Nullable final PushScan scan) {
        if (scan == null || scan.near == null || scan.epoch != MainEpoch.now() || scan.box != player.getBoundingBox() || player.isPassenger()) {
            return player.level().getEntities(player, box);
        }
        final List<Entity> near = scan.near;
        near.removeIf(Entity::isSpectator);
        if (Weft.VERIFY) {
            Verify.check("onesearch", near.equals(player.level().getEntities(player, box)), () -> player + ": " + near + " and " + player.level().getEntities(player, box));
        }
        return near;
    }

    /** How many entities touch, whether they pass or not. */
    public int touching() {
        return this.touching.size();
    }

    /** The entities that pass, at least the first {@code count} of them. The same list every time. */
    public List<Entity> first(final int count, final Predicate<Entity> pushable) {
        while (this.passed.size() < count && this.next < this.touching.size()) {
            this.testNext(pushable);
        }
        return this.passed;
    }

    /** Whether at least {@code count} of the entities that pass are no passengers. */
    public boolean hasNonPassengers(final int count, final Predicate<Entity> pushable) {
        while (this.nonPassengers < count && this.next < this.touching.size()) {
            this.testNext(pushable);
        }
        return this.nonPassengers >= count;
    }

    private void testNext(final Predicate<Entity> pushable) {
        final Entity entity = this.touching.get(this.next++);
        if (pushable.test(entity)) {
            this.passed.add(entity);
            if (!entity.isPassenger()) {
                ++this.nonPassengers;
            }
        }
    }

    /**
     * The predicate remembers the ladder or trapdoor that an entity is on ({@code getLastClimbablePos}), this does it for the
     * entities that it was not asked about. It happens in {@code isCollidable}, the first thing that the predicate calls.
     */
    public void finish(final Predicate<Entity> pushable, final boolean ignoreClimbing) {
        for (final int size = this.touching.size(); this.next < size; ++this.next) {
            final Entity entity = this.touching.get(this.next);
            if (!entity.weft$classInfo.serverClass()) {
                pushable.test(entity);
            } else if (!ignoreClimbing && !entity.isSpectator()) {
                entity.isCollidable(false);
            }
        }
    }
}
