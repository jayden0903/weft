package weft.entity;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.animal.AbstractGolem;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.entity.player.Player;
import weft.Verify;
import weft.Weft;

/**
 * What a mob still knows about the distance to the players from its last look at them, with the help of the {@link DistanceClock}.
 *
 * <p>A mob keeps two distances (fields of the mob itself): to the nearest player of all, which is a lower bound for every group of
 * players, whoever dies, changes the game mode or stops to affect spawning in the meantime; and to the nearest one who counted
 * for despawning, which is an upper bound for as long as he still counts. That he does is asked every time, so nothing has to
 * report such changes.</p>
 */
public final class PlayerReach {

    /** Paper's code has to search. */
    public static final int UNKNOWN = 0;
    /** The nearest player who counts is within the soft limit. */
    public static final int NEAR = 1;
    /** He is beyond the soft limit, but within the hard one. */
    public static final int BETWEEN = 2;
    /** He is beyond both limits, and the mob is one that never despawns. */
    public static final int BEYOND = 3;

    /** The classes whose {@code removeWhenFarAway} is nothing but {@code return false}. */
    private static final List<Class<?>> STAYING = List.of(Animal.class, AbstractGolem.class, Allay.class, WanderingTrader.class, Villager.class, Warden.class);
    private static final ClassValue<Boolean> STAYS = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            return STAYING.stream().anyMatch(owner -> owner.isAssignableFrom(type) && ClassInfo.declaredBy(type, owner, "removeWhenFarAway", double.class));
        }
    };

    private PlayerReach() {
    }

    /** Where {@link Mob#checkDespawn} would find the nearest player, without a search. */
    public static int despawnZone(final Mob mob) {
        if (!DistanceClock.SWITCH.on() || !(mob.level() instanceof final ServerLevel level) || !mob.weft$classInfo.serverClass()) {
            return UNKNOWN;
        }
        final PlayerIndex.Slots slots = level.weft$playerSlots(null);
        if (slots == null || !level.weft$despawnRanges.isCurrent()) {
            return UNKNOWN;
        }
        final int category = mob.getType().getCategory().ordinal();
        final double soft = level.weft$despawnRanges.soft(category);
        final double moved = slots.clock().now() + mob.weft$way - mob.weft$playersSince + DistanceClock.SLACK;
        final double atLeast = mob.weft$anyPlayerDistance - moved;
        final double atMost = mob.weft$countingPlayerDistance + moved;
        final double hard = level.weft$despawnRanges.hard(category);
        final int zone;
        // each comparison is false if a value is unknown (NaN)
        if (atMost <= soft) {
            zone = NEAR;
        } else if (atLeast > soft && atMost <= hard) {
            zone = BETWEEN;
        } else if (atLeast > hard && atMost < DistanceClock.RESET && STAYS.get(mob.getClass())) {
            zone = BEYOND;
        } else {
            return UNKNOWN;
        }
        if (!EntitySelector.PLAYER_AFFECTS_SPAWNING.test(slots.player(mob.weft$countingPlayer))) {
            return UNKNOWN;
        }
        if (Weft.VERIFY) {
            final Player player = level.findNearbyPlayer(mob, -1.0, EntitySelector.PLAYER_AFFECTS_SPAWNING);
            final double distance = player == null ? Double.NaN : Math.sqrt(player.distanceToSqr(mob));
            Verify.check("distanceclock.despawn", player != null && zone == (distance > soft ? distance > hard ? BEYOND : BETWEEN : NEAR) && !(zone == BEYOND && mob.removeWhenFarAway(distance * distance)),
                () -> mob + ": zone " + zone + ", but " + player + " is at " + distance);
        }
        return zone;
    }

    /** {@code level.findNearbyPlayer(mob, -1.0, PLAYER_AFFECTS_SPAWNING)}; the mob remembers what was found. */
    @Nullable
    public static Player findCountingPlayer(final Mob mob) {
        if (DistanceClock.SWITCH.on() && mob.level() instanceof final ServerLevel level) {
            final PlayerIndex.Slots slots = level.weft$playerSlots(null);
            if (slots != null && remember(mob, slots) && mob.weft$countingPlayer >= 0) {
                final Player player = slots.player(mob.weft$countingPlayer);
                if (Weft.VERIFY) {
                    final Player original = level.findNearbyPlayer(mob, -1.0, EntitySelector.PLAYER_AFFECTS_SPAWNING);
                    Verify.check("distanceclock.search", original == player, () -> mob + ": " + original + " and " + player);
                }
                return player;
            }
        }
        return mob.level().findNearbyPlayer(mob, -1.0, EntitySelector.PLAYER_AFFECTS_SPAWNING);
    }

    /** One search. False if it has no answer, then the mob knows nothing. */
    private static boolean remember(final Mob mob, final PlayerIndex.Slots slots) {
        if (!TickThread.isTickThread()) {
            return false; // a plugin that asks from another thread must not write what a turn is reading
        }
        final double x = mob.getX();
        final double y = mob.getY();
        final double z = mob.getZ();
        final int any = slots.nearest(x, y, z, -1.0, null);
        final int counting = any < 0 || EntitySelector.PLAYER_AFFECTS_SPAWNING.test(slots.player(any)) ? any
            : slots.nearest(x, y, z, -1.0, EntitySelector.PLAYER_AFFECTS_SPAWNING);
        if (any < 0) {
            mob.weft$forgetPlayers();
            return false;
        }
        mob.weft$playersSince = slots.clock().start() + mob.weft$way;
        mob.weft$anyPlayerDistance = (float) Math.min(slots.distance(any, x, y, z), DistanceClock.RESET);
        mob.weft$countingPlayer = counting;
        mob.weft$countingPlayerDistance = counting < 0 ? Float.NaN : (float) slots.distance(counting, x, y, z);
        return true;
    }

    /**
     * Whether no player at all is within a distance.
     *
     * @param squared the square of the distance
     */
    static boolean nobodyWithin(final Mob mob, final PlayerIndex.Slots slots, final double squared) {
        double moved = slots.clock().now() + mob.weft$way - mob.weft$playersSince + DistanceClock.SLACK;
        double atLeast = mob.weft$anyPlayerDistance - moved;
        if (!(atLeast > 0.0 && atLeast * atLeast > squared)) {
            // look again only if the answer is old: whoever has a player near him would search twice otherwise
            if (moved < mob.weft$anyPlayerDistance * 0.25 || !remember(mob, slots)) {
                return false;
            }
            moved = slots.clock().now() + mob.weft$way - mob.weft$playersSince + DistanceClock.SLACK;
            atLeast = mob.weft$anyPlayerDistance - moved;
            if (!(atLeast > 0.0 && atLeast * atLeast > squared)) {
                return false;
            }
        }
        if (Weft.VERIFY) {
            for (int i = 0; i < slots.size(); ++i) {
                final Player player = slots.player(i);
                Verify.check("distanceclock.reach", mob.distanceToSqr(player.getX(), player.getY(), player.getZ()) > squared,
                    () -> player + " is within " + Math.sqrt(squared) + " of " + mob);
            }
        }
        return true;
    }

    /** Whether no player of the level, dead or not, spectator or not, is within this distance. Does not search: false can also mean that the mob does not know. */
    public static boolean nobodyNearer(final Mob mob, final double distance) {
        if (!DistanceClock.SWITCH.on() || !(mob.level() instanceof final ServerLevel level)) {
            return false;
        }
        final PlayerIndex.Slots slots = level.weft$playerSlots(null);
        return slots != null && mob.weft$anyPlayerDistance - (slots.clock().now() + mob.weft$way - mob.weft$playersSince + DistanceClock.SLACK) > distance;
    }

    /** Whether the search of a mob for a player with these conditions ends without one in any case. */
    public static boolean nobodyInReach(final Mob mob, final PlayerIndex.Slots slots, final double limit) {
        return DistanceClock.SWITCH.on() && nobodyWithin(mob, slots, limit);
    }

    /**
     * The same for a search among the entities of the level instead of the list of players. The two are not always the same: some
     * plugins take their player NPCs out of the list.
     */
    public static boolean nobodyInReach(final Mob mob, final Class<?> searched, final TargetingConditions conditions) {
        if (!DistanceClock.SWITCH.on() || !Player.class.isAssignableFrom(searched) || !(mob.level() instanceof final ServerLevel level)) {
            return false;
        }
        final double limit = Targeting.limit(conditions, mob);
        final PlayerIndex.Slots slots = limit == Targeting.UNLIMITED ? null : level.weft$playerSlots(null);
        return slots != null && slots.allServerClasses && nobodyWithin(mob, slots, limit) && slots.isEverybodyIn(level);
    }
}
