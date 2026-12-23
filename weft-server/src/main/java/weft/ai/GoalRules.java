package weft.ai;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.DolphinJumpGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.MoveThroughVillageGoal;
import net.minecraft.world.entity.ai.goal.RandomStrollGoal;
import net.minecraft.world.entity.ai.goal.StrollThroughVillageGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.ai.util.GoalUtils;

import static weft.ai.GoalFacts.*;

/**
 * How {@code canUse} of every goal class of the server begins: what has to be true, whether there is a random draw and which,
 * and what changes although the goal refuses. The rules are for exactly these classes; one goal of any other class (also a
 * subclass) makes the whole selector take Paper's way.
 *
 * <p>A rule describes a goal with calls on a {@link Step}. First the facts without which the goal refuses at once and changes
 * nothing, then how it goes on. A rule may read what never changes in the goal, and what reports its changes with
 * {@link Goal#weft$changed()}. {@link GoalCheck} compares all of it with what the goals really do.</p>
 */
public final class GoalRules {

    @FunctionalInterface
    interface Rule {
        void describe(Step step, Goal goal, Mob mob);
    }

    // how a goal goes on if its facts are true
    /** Nothing is certain: Paper's code has to run. */
    static final int ASK = 0;
    /** {@code nextFloat() >= parameter} refuses. */
    static final int CHANCE = 1;
    /** {@code nextInt(parameter) != 0} refuses. */
    static final int ONE_IN = 2;
    /** Refuses and only counts, see {@link Goal#weft$waits()}. */
    static final int WAITS = 3;
    /** Refuses until {@link Goal#weft$nextCheck()}, then {@link #OWN}. */
    static final int TIMED = 4;
    /** Refuses if none of the level's players is within the distance {@code parameter}, otherwise {@link #OWN}. */
    static final int PLAYERS = 5;
    /** {@link Goal#weft$ask()} knows. */
    static final int OWN = 6;
    /** {@code canUse} changes nothing when it refuses, and may be called again when it does not. */
    static final int TWICE = 7;

    /** The description of one goal. Consists of several rows if it depends on a fact how the goal goes on. */
    static final class Step {
        static final int MAX_ROWS = 2;

        final long[] needs = new long[MAX_ROWS];
        final int[] kind = new int[MAX_ROWS];
        final int[] parameter = new int[MAX_ROWS];
        int rows;
        /** The rows depend on something that {@code canUse}, {@code start} or {@code stop} changes. */
        boolean changing;
        private long next;

        void clear() {
            this.rows = 0;
            this.changing = false;
            this.next = 0L;
        }

        Step needs(final long facts) {
            this.next |= facts;
            return this;
        }

        Step changing() {
            this.changing = true;
            return this;
        }

        private void row(final int kind, final int parameter) {
            this.needs[this.rows] = this.next;
            this.kind[this.rows] = kind;
            this.parameter[this.rows++] = parameter;
            this.next = 0L;
        }

        void ask() {
            this.row(ASK, 0);
        }

        void own() {
            this.row(OWN, 0);
        }

        void twice() {
            this.row(TWICE, 0);
        }

        void chance(final float probability) {
            this.row(CHANCE, Float.floatToRawIntBits(probability));
        }

        /** @param bound 0 if there is no draw */
        void oneIn(final int bound) {
            this.row(bound > 0 ? ONE_IN : ASK, bound);
        }

        void waits(final Goal goal) {
            this.changing().row(goal.weft$waits() > 0 ? WAITS : OWN, 0);
        }

        void melee() {
            this.changing().row(TIMED, 0);
        }

        void players(final Goal goal) {
            // rounded up
            this.changing().row(PLAYERS, Float.floatToRawIntBits(Math.nextUp((float) goal.weft$playerRange())));
        }
    }

    private static final Map<String, Rule> RULES = new HashMap<>();
    private static final String PACKAGE = "net.minecraft.world.entity.";

    private static final ClassValue<Rule> OF_CLASS = new ClassValue<>() {
        @Override
        protected Rule computeValue(final Class<?> type) {
            final String name = type.getName();
            return weft.entity.ClassInfo.isVanilla(type) && name.startsWith(PACKAGE) ? RULES.get(name.substring(PACKAGE.length())) : null;
        }
    };

    private static final ClassValue<Boolean> INTERRUPTABLE = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            return weft.entity.ClassInfo.declaredBy(type, Goal.class, "isInterruptable");
        }
    };

    private GoalRules() {
    }

    /** Null if nothing is known about the class. */
    @Nullable
    static Rule of(final Class<?> type) {
        return OF_CLASS.get(type);
    }

    /** Whether {@code isInterruptable} always gives the same answer. */
    public static boolean isInterruptableForGood(final Class<? extends Goal> type) {
        return INTERRUPTABLE.get(type);
    }

    /** The binary names, without {@code net.minecraft.world.entity.}, for the test. */
    static Set<String> names() {
        return RULES.keySet();
    }

    private static void rule(final Rule rule, final String... names) {
        for (final String name : names) {
            if (RULES.put(name, rule) != null) {
                throw new IllegalStateException(name);
            }
        }
    }

    private static void needs(final long facts, final String... names) {
        rule((step, goal, mob) -> step.needs(facts).ask(), names);
    }

    private static void own(final String... names) {
        rule((step, goal, mob) -> step.own(), names);
    }

    private static void twice(final String... names) {
        rule((step, goal, mob) -> step.twice(), names);
    }

    private static void stroll(final Step step, final Goal goal) {
        final RandomStrollGoal stroll = (RandomStrollGoal) goal;
        final int bound = stroll.weft$bound();
        // a triggered goal does not look at the time either
        step.changing().needs(bound > 0 && stroll.weft$checksNoActionTime() ? NOT_CONTROLLED | ACTIVE : NOT_CONTROLLED).oneIn(bound);
    }

    private static void nearest(final Step step, final Goal goal) {
        step.oneIn(((NearestAttackableTargetGoal<?>) goal).weft$bound());
    }

    static {
        // ---- moving
        needs(FLOATS, "ai.goal.FloatGoal");
        needs(DAMAGED,
            "ai.goal.PanicGoal", "TamableAnimal$TamableAnimalPanicGoal", "animal.Rabbit$RabbitPanicGoal", "animal.Panda$PandaPanicGoal",
            "animal.Fox$FoxPanicGoal", "animal.Turtle$TurtlePanicGoal");
        needs(IN_LOVE, "ai.goal.BreedGoal", "animal.Turtle$TurtleBreedGoal", "animal.Panda$PandaBreedGoal", "animal.Fox$FoxBreedGoal");
        needs(BABY, "ai.goal.FollowParentGoal", "animal.Fox$FoxFollowParentGoal");
        needs(COLLIDED, "ai.goal.OpenDoorGoal", "ai.goal.BreakDoorGoal", "monster.AbstractIllager$RaiderOpenDoorGoal");
        needs(IN_POWDER_SNOW, "ai.goal.ClimbOnTopOfPowderSnowGoal");
        needs(ASTRAY, "ai.goal.MoveTowardsRestrictionGoal");
        needs(DAY | NO_TARGET | BURNING, "ai.goal.FleeSunGoal");
        rule((step, goal, mob) -> step.needs(DAY).twice(), "ai.goal.RestrictSunGoal");
        rule((step, goal, mob) -> stroll(step, goal),
            "ai.goal.RandomStrollGoal", "ai.goal.WaterAvoidingRandomStrollGoal", "ai.goal.WaterAvoidingRandomFlyingGoal",
            "ai.goal.RandomSwimmingGoal", "ai.goal.GolemRandomStrollInVillageGoal", "animal.Parrot$ParrotWanderGoal");
        rule((step, goal, mob) -> stroll(step.needs(OUTSIDE_VILLAGE), goal), "ai.goal.MoveBackToVillageGoal");
        own("animal.AbstractFish$FishSwimGoal", "animal.Turtle$TurtleRandomStrollGoal", "monster.Silverfish$SilverfishMergeWithStoneGoal");
        rule((step, goal, mob) -> step.needs(NOT_CONTROLLED | NOT_DAY).oneIn(((StrollThroughVillageGoal) goal).weft$bound()),
            "ai.goal.StrollThroughVillageGoal", "animal.Fox$FoxStrollThroughVillageGoal");
        rule((step, goal, mob) -> {
            final MoveThroughVillageGoal village = (MoveThroughVillageGoal) goal;
            step.changing();
            if (village.weft$forgets() || !GoalUtils.hasGroundPathNavigation(mob)) {
                step.ask();
            } else {
                step.needs(village.weft$isOnlyAtNight() ? NEAR_VILLAGE_AT_NIGHT : NEAR_VILLAGE).ask();
            }
        }, "ai.goal.MoveThroughVillageGoal");
        rule((step, goal, mob) -> step.waits(goal), "animal.Rabbit$RaidGardenGoal", "monster.Drowned$DrownedGoToBeachGoal");
        rule((step, goal, mob) -> step.needs(GRIEFING).waits(goal), "ai.goal.RemoveBlockGoal", "monster.Zombie$ZombieAttackTurtleEggGoal");
        own("ai.goal.CatLieOnBedGoal", "ai.goal.CatSitOnBlockGoal", "animal.Fox$FoxEatBerriesGoal", "animal.Turtle$TurtleGoToWaterGoal",
            "animal.Turtle$TurtleLayEggGoal", "monster.Strider$StriderGoToLavaGoal");
        own("ai.goal.FollowFlockLeaderGoal", "animal.Turtle$TurtleGoHomeGoal", "monster.Vex$VexRandomMoveGoal");
        rule((step, goal, mob) -> step.oneIn(((DolphinJumpGoal) goal).weft$bound()), "ai.goal.DolphinJumpGoal");
        needs(RIDDEN, "ai.goal.RunAroundLikeCrazyGoal");
        needs(TAME | NOT_SITTING, "animal.Cat$CatRelaxOnOwnerGoal");
        needs(DAY | NOT_IN_WATER, "monster.Drowned$DrownedGoToWaterGoal");
        needs(IN_WATER | ATTACKED, "animal.Squid$SquidFleeGoal");
        needs(WET, "monster.Slime$SlimeFloatGoal");
        twice("animal.Fox$FoxFloatGoal", "ai.goal.BreathAirGoal", "ai.goal.TryFindWaterGoal", "ai.goal.FollowOwnerGoal",
            "ai.goal.LandOnOwnersShoulderGoal", "ai.goal.SitWhenOrderedToGoal", "ai.goal.FollowMobGoal", "ai.goal.FollowBoatGoal",
            "ai.goal.PathfindToRaidGoal", "animal.Turtle$TurtleTravelGoal", "monster.Drowned$DrownedSwimUpGoal",
            "monster.Ghast$RandomFloatAroundGoal", "monster.PatrollingMonster$LongDistancePatrolGoal", "npc.WanderingTrader$WanderToPositionGoal",
            "animal.Dolphin$DolphinSwimToTreasureGoal", "animal.Fox$StalkPreyGoal", "animal.Fox$FaceplantGoal", "raid.Raider$RaiderCelebration");
        own("raid.Raider$ObtainRaidLeaderBannerGoal", "raid.Raider$RaiderMoveThroughVillageGoal", "animal.Fox$SeekShelterGoal", "animal.Fox$SleepGoal");
        // an event for every jump, always running, or the whole search is the question
        rule((step, goal, mob) -> step.ask(), "monster.Slime$SlimeKeepOnJumpingGoal", "ai.goal.LlamaFollowCaravanGoal",
            "animal.Squid$SquidRandomMovementGoal", "monster.Phantom$PhantomCircleAroundAnchorGoal", "animal.horse.SkeletonTrapGoal");

        // ---- looking
        rule((step, goal, mob) -> step.chance(0.02F), "ai.goal.RandomLookAroundGoal");
        rule((step, goal, mob) -> step.chance(((LookAtPlayerGoal) goal).weft$probability()),
            "ai.goal.LookAtPlayerGoal", "ai.goal.InteractGoal", "animal.Fox$FoxLookAtPlayerGoal", "animal.Panda$PandaLookAtPlayerGoal");
        rule((step, goal, mob) -> step.needs(DAY).oneIn(8000), "ai.goal.OfferFlowerGoal");
        rule((step, goal, mob) -> {
            step.needs(SPAWN_RANGE | NOT_BABY).oneIn(1000);
            step.needs(SPAWN_RANGE | BABY).oneIn(50);
        }, "ai.goal.EatBlockGoal");
        rule((step, goal, mob) -> step.waits(goal), "ai.goal.RandomStandGoal");
        rule((step, goal, mob) -> step.ask(), "monster.Ghast$GhastLookGoal");
        twice("ai.goal.LookAtTradingPlayerGoal", "ai.goal.TradeWithPlayerGoal", "monster.Slime$SlimeRandomDirectionGoal",
            "animal.Pufferfish$PufferfishPuffGoal", "animal.Panda$PandaSitGoal", "animal.Dolphin$PlayWithItemsGoal");
        own("ai.goal.UseItemGoal", "animal.Fox$PerchAndSearchGoal", "animal.Fox$FoxSearchForItemsGoal", "animal.Panda$PandaLieOnBackGoal",
            "animal.Panda$PandaRollGoal", "animal.Panda$PandaSneezeGoal", "monster.Shulker$ShulkerPeekGoal",
            "monster.EnderMan$EndermanLeaveBlockGoal", "monster.EnderMan$EndermanTakeBlockGoal");

        // ---- players and others near by
        rule((step, goal, mob) -> {
            if (goal.weft$waits() > 0) {
                step.waits(goal);
            } else {
                step.players(goal);
            }
        }, "ai.goal.TemptGoal", "animal.Cat$CatTemptGoal", "animal.Ocelot$OcelotTemptGoal");
        rule((step, goal, mob) -> step.players(goal), "animal.Dolphin$DolphinSwimWithPlayerGoal", "ai.goal.BegGoal");
        own("ai.goal.AvoidEntityGoal", "animal.Rabbit$RabbitAvoidEntityGoal", "animal.Ocelot$OcelotAvoidEntityGoal", "animal.Panda$PandaAvoidGoal",
            "animal.Wolf$WolfAvoidEntityGoal");
        rule((step, goal, mob) -> step.needs(WILD).own(), "animal.Cat$CatAvoidEntityGoal");

        // ---- bees
        twice("animal.Bee$BeeGoToHiveGoal", "animal.Bee$BeeGoToKnownFlowerGoal", "animal.Bee$BeeLocateHiveGoal", "animal.Bee$ValidateFlowerGoal",
            "animal.Bee$ValidateHiveGoal");
        own("animal.Bee$BeeEnterHiveGoal", "animal.Bee$BeePollinateGoal", "animal.Bee$BeeGrowCropGoal", "animal.Bee$BeeWanderGoal",
            "animal.Bee$BeeBecomeAngryTargetGoal");

        // ---- fighting
        rule((step, goal, mob) -> step.melee(),
            "ai.goal.MeleeAttackGoal", "ai.goal.ZombieAttackGoal", "monster.Drowned$DrownedAttackGoal", "animal.PolarBear$PolarBearMeleeAttackGoal",
            "monster.Spider$SpiderAttackGoal", "animal.Bee$BeeAttackGoal", "monster.AbstractSkeleton$1");
        own("animal.Fox$FoxMeleeAttackGoal", "animal.Panda$PandaAttackGoal", "ai.goal.LeapAtTargetGoal", "ai.goal.MoveTowardsTargetGoal",
            "monster.EnderMan$EndermanFreezeWhenLookedAt", "monster.Vindicator$VindicatorBreakDoorGoal", "monster.Evoker$EvokerWololoSpellGoal");
        needs(SWELLS, "ai.goal.SwellGoal");
        needs(HAS_TARGET,
            "ai.goal.RangedBowAttackGoal", "ai.goal.RangedCrossbowAttackGoal", "ai.goal.RangedAttackGoal", "monster.Drowned$DrownedTridentAttackGoal",
            "ai.goal.OcelotAttackGoal", "monster.Slime$SlimeAttackGoal", "monster.Blaze$BlazeAttackGoal", "monster.Guardian$GuardianAttackGoal",
            "monster.Ghast$GhastShootFireballGoal", "monster.Vex$VexChargeAttackGoal", "monster.Shulker$ShulkerAttackGoal",
            "monster.Phantom$PhantomAttackStrategyGoal", "monster.Phantom$PhantomSweepAttackGoal", "raid.Raider$HoldGroundAttackGoal",
            "animal.Fox$FoxPounceGoal", "monster.Evoker$EvokerSummonSpellGoal", "monster.Evoker$EvokerAttackSpellGoal",
            "monster.Illusioner$IllusionerMirrorSpellGoal", "monster.Illusioner$IllusionerBlindnessSpellGoal");
        twice("boss.wither.WitherBoss$WitherDoNothingGoal", "monster.Silverfish$SilverfishWakeUpFriendsGoal",
            "monster.SpellcasterIllager$SpellcasterCastingSpellGoal", "monster.Evoker$EvokerCastingSpellGoal");

        // ---- choosing a target
        rule((step, goal, mob) -> step.needs(ATTACKED).own(),
            "ai.goal.target.HurtByTargetGoal", "animal.Bee$BeeHurtByOtherGoal", "animal.Panda$PandaHurtByTargetGoal",
            "animal.PolarBear$PolarBearHurtByTargetGoal", "animal.horse.Llama$LlamaHurtByTargetGoal");
        rule((step, goal, mob) -> nearest(step, goal), "ai.goal.target.NearestAttackableTargetGoal", "animal.horse.Llama$LlamaAttackWolfGoal",
            "animal.Fox$DefendTrustedTargetGoal");
        rule((step, goal, mob) -> nearest(step.needs(DARK), goal), "monster.Spider$SpiderTargetGoal");
        rule((step, goal, mob) -> nearest(step.needs(WILD), goal), "ai.goal.target.NonTameRandomTargetGoal");
        own("ai.goal.target.NearestAttackableWitchTargetGoal", "ai.goal.target.NearestHealableRaiderTargetGoal",
            "animal.PolarBear$PolarBearAttackPlayersGoal", "monster.Shulker$ShulkerDefenseAttackGoal", "monster.Shulker$ShulkerNearestAttackGoal",
            "monster.Vindicator$VindicatorJohnnyAttackGoal", "ai.goal.target.OwnerHurtTargetGoal", "ai.goal.target.OwnerHurtByTargetGoal");
        rule((step, goal, mob) -> step.waits(goal), "monster.Phantom$PhantomAttackPlayerTargetGoal");
        needs(LEASHED, "animal.horse.TraderLlama$TraderLlamaDefendWanderingTraderGoal");
        twice("ai.goal.target.ResetUniversalAngerTargetGoal", "monster.Vex$VexCopyOwnerTargetGoal");
        // the first asks every player of the world whether he looks at the enderman, with an event, the second one fills the memory of the eyes
        rule((step, goal, mob) -> step.ask(), "monster.EnderMan$EndermanLookForPlayerGoal", "ai.goal.target.DefendVillageTargetGoal");
    }
}
