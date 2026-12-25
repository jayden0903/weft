package weft.team;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.OminousItemSpawner;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.decoration.BlockAttachedEntity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.Vex;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.projectile.EvokerFangs;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ThrownEnderpearl;
import net.minecraft.world.entity.projectile.ThrownPotion;
import net.minecraft.world.entity.vehicle.AbstractBoat;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.MinecartHopper;
import weft.entity.ClassInfo;

/**
 * What the turn of an entity of this class can touch. How far it writes is known from the code, how far it looks is learned from the gates: for each state in which a
 * mob can be a range for each {@link Interests interest}. Ranges only grow, and only between two passes.
 */
final class Kind {

    static final int LIVING = 0;
    static final int PLAYER = 1;
    static final int ITEM = 2;
    static final int ORB = 3;
    static final int PROJECTILE = 4;
    static final int VEHICLE = 5;
    /** Touches nobody and nobody moves it. */
    static final int STILL = 6;
    static final int OTHER = 7;

    // what a mob is up to: long ranges are only for those that need them now
    static final int STATES = 32;
    private static final int BABY = 1;
    private static final int IN_LOVE = 2;
    private static final int HURT = 4;
    /** A sensor of its brain looks around in the next turn. */
    private static final int SENSING = 8;
    /** It only goes on with what it does: mobs look for new goals in every other tick, see {@code Mob.serverAiStep}. */
    private static final int BUSY = 16;

    private static final int[] MEETS = {
        1 << LIVING | 1 << PLAYER | 1 << ITEM | 1 << PROJECTILE | 1 << VEHICLE | 1 << OTHER,
        0,
        1 << ITEM,
        1 << ORB,
        1 << LIVING | 1 << PLAYER | 1 << PROJECTILE | 1 << VEHICLE | 1 << OTHER | 1 << ITEM,
        1 << LIVING | 1 << PLAYER | 1 << VEHICLE | 1 << OTHER,
        0,
        0xFF
    };

    /** What another run has learned, only to compare runs: what is not in the plan the first time can come in another order. */
    private static final List<String> KNOWN = readKnown();

    /** What the mobs of the game have been seen to do. Otherwise each server would find it out again, and the order of the first turns of each kind would be another one than Paper's. */
    private static final String SHIPPED = "/weft/team-known.txt";

    private static List<String> readKnown() {
        final List<String> lines = new ArrayList<>();
        final String file = System.getProperty("weft.team.known");
        try (final java.io.InputStream shipped = Boolean.getBoolean("weft.team.forget") ? null : Kind.class.getResourceAsStream(SHIPPED)) {
            if (shipped != null) {
                new String(shipped.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).lines().filter(line -> !line.isEmpty() && !line.startsWith("#")).forEach(lines::add);
            }
            if (file != null && java.nio.file.Files.exists(java.nio.file.Path.of(file))) {
                lines.addAll(java.nio.file.Files.readAllLines(java.nio.file.Path.of(file)));
            }
        } catch (final java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return lines;
    }

    private static final List<Kind> ALL = new ArrayList<>();
    private static final ClassValue<Kind> CACHE = new ClassValue<>() {
        @Override
        protected Kind computeValue(final Class<?> type) {
            return new Kind(type);
        }
    };

    final Class<?> type;
    final int group;
    /** Everybody before it has to be done, and nobody after it begins before it is. */
    final boolean fence;
    /** A class of a plugin: nobody knows what its turns do. */
    final boolean ofPlugin;
    /** Plugins hear so many turns of this kind that they are loud. Changed by the main thread between two passes. */
    boolean isHeard;
    /** Its turns and the calls of listeners in them since {@link #isHeard} was looked at. */
    private int turns;
    private int calls;
    /** So far around its box it can write others, without its own way. */
    final double reach;
    /** The groups that it can write. */
    final int meets;
    private final boolean ages;
    private final boolean breeds;

    /** The interests that an entity of this class matches. 0 until one was seen. */
    long member;
    private volatile boolean seen;
    private boolean thinks;
    /** For each state a mask of interests, and the ranges of each. */
    final long[] wants = new long[STATES];
    final float[] range = new float[STATES * Interests.MOST];
    final float[] high = new float[STATES * Interests.MOST];
    /** For each state a bit: what it refers to has to be asked for, see {@link weft.turn.Links}. */
    int links;
    /** The same for everybody that it sees. */
    int sees;

    private Kind(final Class<?> type) {
        this.type = type;
        this.group = groupOf(type);
        this.ofPlugin = !ClassInfo.isVanilla(type);
        this.fence = List.of(EnderDragon.class, WitherBoss.class, Warden.class, PrimedTnt.class, LightningBolt.class, EndCrystal.class)
            .stream().anyMatch(dear -> dear.isAssignableFrom(type))
            || Team.IDS && type == ThrownEnderpearl.class; // when it lands its owner is somewhere else, and who looks at a player has no place in the order
        this.reach = type == FireworkRocketEntity.class ? 5.5 : ThrownPotion.class.isAssignableFrom(type) ? 4.5 : this.group == ITEM ? 0.75 : 1.0;
        this.meets = MEETS[this.group] | (type == MinecartHopper.class ? 1 << ITEM : 0) | (this.ofPlugin ? MEETS[LIVING] : 0);
        this.ages = AgeableMob.class.isAssignableFrom(type);
        this.breeds = Animal.class.isAssignableFrom(type);
        this.links = type == Vex.class ? -1 : 0; // see CardPlan: it takes what its owner has just found
        synchronized (ALL) {
            ALL.add(this);
        }
        for (final String line : KNOWN) {
            final String[] parts = line.split(" ");
            if (parts[0].equals(type.getName())) {
                final int state = Integer.parseInt(parts[1]);
                switch (parts[2]) {
                    case "links" -> this.links |= 1 << state;
                    case "sees" -> this.sees |= 1 << state;
                    default -> this.remember(state, Interests.indexOfKey(parts[2]), Float.parseFloat(parts[3]), Float.parseFloat(parts[4]));
                }
            }
        }
    }

    /** Before the first pass. */
    static void learnKnown() {
        for (final String line : KNOWN) {
            final String[] parts = line.split(" ");
            if (parts.length == 5) {
                Interests.addKey(parts[2]);
            }
        }
    }

    static void writeKnown(final String file) {
        final List<String> lines = new ArrayList<>(KNOWN);
        synchronized (ALL) {
            for (final Kind kind : ALL) {
                for (int state = 0; state < STATES; ++state) {
                    final String front = kind.type.getName() + " " + state + " ";
                    if ((kind.links & 1 << state) != 0) lines.add(front + "links");
                    if ((kind.sees & 1 << state) != 0) lines.add(front + "sees");
                    for (int i = 0; i < Interests.count(); ++i) {
                        if ((kind.wants[state] & 1L << i) != 0) {
                            lines.add(front + Interests.key(Interests.type(i)) + " " + kind.range[state * Interests.MOST + i] + " " + kind.high[state * Interests.MOST + i]);
                        }
                    }
                }
            }
        }
        try {
            java.nio.file.Files.write(java.nio.file.Path.of(file), new java.util.TreeSet<>(lines));
        } catch (final java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private void remember(final int state, final int interest, final float range, final float high) {
        if (interest < 0) {
            return;
        }
        final int index = state * Interests.MOST + interest;
        this.wants[state] |= 1L << interest;
        this.range[index] = Math.max(this.range[index], range);
        this.high[index] = Math.max(this.high[index], high);
    }

    private static int groupOf(final Class<?> type) {
        if (ServerPlayer.class.isAssignableFrom(type)) {
            return PLAYER;
        } else if (LivingEntity.class.isAssignableFrom(type)) {
            return LIVING;
        } else if (ItemEntity.class.isAssignableFrom(type)) {
            return ITEM;
        } else if (type == ExperienceOrb.class) {
            return ORB;
        } else if (Projectile.class.isAssignableFrom(type)) {
            return PROJECTILE;
        } else if (AbstractMinecart.class.isAssignableFrom(type) || AbstractBoat.class.isAssignableFrom(type)) {
            return VEHICLE;
        } else if (Display.class.isAssignableFrom(type) || type == Marker.class || type == Interaction.class || BlockAttachedEntity.class.isAssignableFrom(type)
            || type == OminousItemSpawner.class) {
            return STILL;
        } else if (type == AreaEffectCloud.class || type == EvokerFangs.class || type == FallingBlockEntity.class) {
            return OTHER;
        }
        return OTHER;
    }

    /** Whether {@link #member} is up to date. */
    boolean isSeen() {
        return this.seen;
    }

    /** Null if nobody has seen one of its class before: then the main thread has to ask for it. Any thread. */
    @javax.annotation.Nullable
    static Kind known(final Entity entity) {
        final Kind kind = CACHE.get(entity.getClass());
        return kind.seen ? kind : null;
    }

    static Kind of(final Entity entity) {
        final Kind kind = CACHE.get(entity.getClass());
        if (!kind.seen) {
            kind.see(entity);
        }
        return kind;
    }

    private synchronized void see(final Entity entity) {
        this.member = Interests.maskOf(entity);
        this.thinks = entity instanceof final LivingEntity living && living.getBrain().weft$isUsed();
        this.seen = true;
    }

    /** Main thread, between two passes. */
    static void newInterest() {
        synchronized (ALL) {
            for (final Kind kind : ALL) {
                kind.seen = false;
            }
        }
    }

    /** One thread, while a plan is made. */
    void hasTurn() {
        ++this.turns;
    }

    /** Main thread, while nobody else runs or before its own listeners. */
    void calls() {
        ++this.calls;
    }

    /** Main thread, now and then between two passes. A turn that calls stands until the main thread has time, and then the others stand: if that is every eighth, it can as well do all of them. */
    static void listen() {
        synchronized (ALL) {
            for (final Kind kind : ALL) {
                if (kind.turns >= 200) {
                    final boolean before = kind.isHeard;
                    kind.isHeard = kind.group != PROJECTILE && kind.calls * (before ? 16L : 8L) > kind.turns;
                    if (kind.isHeard != before && Team.LOG != 0) {
                        com.mojang.logging.LogUtils.getLogger().info("[weft-team] Turns of {} are {} from now on: {} calls of plugins in {} turns", kind.name(), kind.isHeard ? "loud" : "quiet", kind.calls, kind.turns);
                    }
                    kind.turns = kind.calls = 0;
                }
            }
        }
    }

    int stateOf(final Entity entity) {
        if (this.group != LIVING || !(entity instanceof final Mob mob)) {
            return 0;
        }
        int state = mob.lastHurtByMob != null || mob.hurtTime > 0 ? HURT : 0;
        if (this.ages && ((AgeableMob)mob).getAge() < 0) {
            state |= BABY;
        }
        if (this.breeds && ((Animal)mob).inLove > 0) {
            state |= IN_LOVE;
        }
        if (this.thinks && mob.getBrain().weft$sensesNext()) {
            state |= SENSING;
        }
        if ((mob.tickCount + 1 + mob.getId() & 1) != 0 && mob.tickCount > 0) {
            state |= BUSY;
        }
        return state;
    }

    /** The same state in a tick of the other kind. */
    static int otherTick(final int state) {
        return state ^ BUSY;
    }

    /** Main thread, between two passes. */
    void learn(final int state, final Object type, final double range, final double high) {
        final int interest = Interests.add(type);
        this.remember(state, interest, round(range), round(high));
    }

    /** Main thread, between two passes: it looks at somebody who was not in the plan. First at those it refers to, and if that was not enough at everybody it sees. */
    void learnLinks(final int state) {
        if (this.linksBefore != Team.passes() && (this.links & 1 << state) != 0) {
            this.sees |= 1 << state;
            ++linksLearned;
        } else if ((this.links & 1 << state) == 0) {
            this.links |= 1 << state;
            this.linksBefore = Team.passes();
            ++linksLearned;
        }
    }

    private int linksBefore = -1;
    /** Grows when {@link #links} or {@link #sees} of any kind do. Main thread. */
    static int linksLearned;

    private static float round(final double range) {
        return (float)(range > 8.0 ? Math.ceil(range / 8.0) * 8.0 : Math.ceil(range));
    }

    String name() {
        return this.type.getSimpleName();
    }

    static String stateName(final int state) {
        return state == 0 ? "" : ((state & BABY) != 0 ? " baby" : "") + ((state & IN_LOVE) != 0 ? " in love" : "") + ((state & HURT) != 0 ? " hurt" : "")
            + ((state & SENSING) != 0 ? " sensing" : "") + ((state & BUSY) != 0 ? " busy" : "");
    }

    static List<String> describe() {
        final List<String> lines = new ArrayList<>();
        synchronized (ALL) {
            for (final Kind kind : ALL) {
                for (int state = 0; state < STATES; ++state) {
                    if (kind.wants[state] == 0L && (kind.links & 1 << state) == 0) {
                        continue;
                    }
                    final StringBuilder line = new StringBuilder("  ").append(kind.name()).append(stateName(state)).append(':');
                    for (int i = 0; i < Interests.count(); ++i) {
                        if ((kind.wants[state] & 1L << i) != 0) {
                            line.append(' ').append(Interests.name(Interests.type(i))).append(' ').append((int)kind.range[state * Interests.MOST + i]);
                        }
                    }
                    lines.add(line.append((kind.links & 1 << state) != 0 ? " and whom it knows" : "").append((kind.sees & 1 << state) != 0 ? " and sees" : "").toString());
                }
            }
        }
        return lines;
    }
}
