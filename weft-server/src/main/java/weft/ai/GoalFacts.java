package weft.ai;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.level.GameRules;

/**
 * The questions with which {@code Goal.canUse} of the server's goals begins, one bit each. Answering them changes nothing (except
 * that {@link LivingEntity#getLastDamageSource} forgets an old one, as Paper does at the same place).
 *
 * <p>A mob that keeps the answers instead of asking has to notice every change of what {@link #of} reads.</p>
 */
public final class GoalFacts {

    /** Deep enough in water to swim, or in lava. */
    public static final long FLOATS = 1L;
    /** In water or lava. */
    public static final long WET = 1L << 1;
    public static final long IN_WATER = 1L << 2;
    public static final long NOT_IN_WATER = 1L << 3;
    /** Damaged in the last 40 ticks. */
    public static final long DAMAGED = 1L << 4;
    /** Remembers who attacked it. */
    public static final long ATTACKED = 1L << 5;
    public static final long HAS_TARGET = 1L << 6;
    public static final long NO_TARGET = 1L << 7;
    public static final long IN_LOVE = 1L << 8;
    public static final long BABY = 1L << 9;
    public static final long NOT_BABY = 1L << 10;
    public static final long COLLIDED = 1L << 11;
    public static final long IN_POWDER_SNOW = 1L << 12;
    /** Outside of the area it is restricted to. */
    public static final long ASTRAY = 1L << 13;
    public static final long DAY = 1L << 14;
    public static final long NOT_DAY = 1L << 15;
    public static final long BURNING = 1L << 16;
    public static final long NOT_CONTROLLED = 1L << 17;
    /** A player was near in the last 100 ticks. */
    public static final long ACTIVE = 1L << 18;
    public static final long GRIEFING = 1L << 19;
    public static final long TAME = 1L << 20;
    public static final long WILD = 1L << 21;
    public static final long NOT_SITTING = 1L << 22;
    /** A creeper that swells or has a target near enough. */
    public static final long SWELLS = 1L << 23;
    /** For {@code EatBlockGoal}: a player is near enough for mobs to spawn in this chunk. */
    public static final long SPAWN_RANGE = 1L << 24;
    /** The place looks dark to it. */
    public static final long DARK = 1L << 25;
    public static final long NEAR_VILLAGE = 1L << 26;
    /** {@link #NEAR_VILLAGE} and {@link #NOT_DAY}, in this order of cost. */
    public static final long NEAR_VILLAGE_AT_NIGHT = 1L << 27;
    public static final long OUTSIDE_VILLAGE = 1L << 28;
    public static final long RIDDEN = 1L << 29;
    public static final long LEASHED = 1L << 30;

    private GoalFacts() {
    }

    /** Those that nearly every mob asks for and that need nothing but its fields: no loop and no jump table for them. */
    private static final long USUAL = FLOATS | DAMAGED | ATTACKED | HAS_TARGET | NO_TARGET | NOT_CONTROLLED | ACTIVE;

    /** Those of {@code asked} that are true now. */
    public static long of(final Mob mob, final long asked) {
        long facts = NOT_CONTROLLED | (mob.getNoActionTime() < 100 ? ACTIVE : 0L);
        if (mob.isVehicle() && mob.hasControllingPassenger()) {
            facts &= ~NOT_CONTROLLED;
        }
        if ((asked & FLOATS) != 0L && holds(mob, 0)) {
            facts |= FLOATS;
        }
        if ((asked & DAMAGED) != 0L && mob.weft$hasLastDamageSource()) {
            facts |= DAMAGED;
        }
        if ((asked & ATTACKED) != 0L && mob.getLastHurtByMob() != null) {
            facts |= ATTACKED;
        }
        if ((asked & (HAS_TARGET | NO_TARGET)) != 0L) {
            facts |= mob.getTarget() != null ? HAS_TARGET : NO_TARGET;
        }
        for (long rest = asked & ~USUAL; rest != 0L; rest &= rest - 1L) {
            final long fact = rest & -rest;
            if (holds(mob, Long.numberOfTrailingZeros(fact))) {
                facts |= fact;
            }
        }
        return facts & asked;
    }

    private static boolean holds(final Mob mob, final int fact) {
        return switch (fact) {
            case 0 -> mob.isInWater() && mob.getFluidHeight(FluidTags.WATER) > mob.getFluidJumpThreshold() || mob.isInLava();
            case 1 -> mob.isInWater() || mob.isInLava();
            case 2 -> mob.isInWater();
            case 3 -> !mob.isInWater();
            case 4 -> mob.getLastDamageSource() != null;
            case 5 -> mob.getLastHurtByMob() != null;
            case 6 -> mob.getTarget() != null;
            case 7 -> mob.getTarget() == null;
            case 8 -> ((Animal) mob).isInLove();
            case 9 -> mob.isBaby();
            case 10 -> !mob.isBaby();
            case 11 -> mob.horizontalCollision;
            case 12 -> mob.wasInPowderSnow || mob.isInPowderSnow;
            case 13 -> !mob.isWithinRestriction();
            case 14 -> mob.level().isDay();
            case 15 -> !mob.level().isDay();
            case 16 -> mob.isOnFire();
            case 17 -> !mob.hasControllingPassenger();
            case 18 -> mob.getNoActionTime() < 100;
            case 19 -> ((ServerLevel) mob.level()).getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING);
            case 20 -> ((TamableAnimal) mob).isTame();
            case 21 -> !((TamableAnimal) mob).isTame();
            case 22 -> !((TamableAnimal) mob).isOrderedToSit();
            case 23 -> {
                final LivingEntity target = mob.getTarget();
                yield ((Creeper) mob).getSwellDir() > 0 || target != null && mob.distanceToSqr(target) < 9.0;
            }
            case 24 -> ((ServerLevel) mob.level()).chunkSource.chunkMap.anyPlayerCloseEnoughForSpawning(mob.chunkPosition());
            case 25 -> !(mob.getLightLevelDependentMagicValue() >= 0.5F);
            case 26 -> ((ServerLevel) mob.level()).isCloseToVillage(mob.blockPosition(), 6);
            case 27 -> !mob.level().isDay() && ((ServerLevel) mob.level()).isCloseToVillage(mob.blockPosition(), 6);
            case 28 -> !((ServerLevel) mob.level()).isVillage(mob.blockPosition());
            case 29 -> mob.isVehicle();
            case 30 -> mob.isLeashed();
            default -> throw new IllegalArgumentException("fact " + fact);
        };
    }
}
