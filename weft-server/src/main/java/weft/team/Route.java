package weft.team;

import ca.spottedleaf.moonrise.common.list.IteratorSafeOrderedReferenceSet;
import io.papermc.paper.event.entity.EntityMoveEvent;
import io.papermc.paper.event.player.PlayerInventorySlotChangeEvent;
import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import io.papermc.paper.event.player.PlayerUntrackEntityEvent;
import java.util.List;
import java.util.Locale;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.LingeringPotionSplashEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerAttemptPickupItemEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.event.vehicle.VehicleUpdateEvent;
import org.bukkit.plugin.RegisteredListener;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.area.Area;
import weft.net.TrackerPass;

/**
 * Which kinds of work in a large area several threads share: the turns of its entities, the second halves of its players, its tracker. Every other kind goes down the path that it has with one thread,
 * and if none is left, and there is no other area to run, nobody is woken in the whole tick ({@link weft.area.Crew#sendAway}).
 *
 * <p><b>Nothing is measured or tried out.</b> The answer follows from what is there: who listens to the events that such turns set off, how many turns set some off, how many can not run beside
 * others, and how many there are at all. A listener alone says little, nearly every server has one for damage. It counts where the turns do call it: a crowd whose players have just hit each other
 * calls plugins all the time, and at each call all threads of a team stand still. The same players in a town do not.</p>
 *
 * <p>What is in an area is counted once a second and when somebody begins or stops to listen. How many turns there are is looked at in every tick. Main thread only, but for {@link #shares}: that is
 * written before the others begin.</p>
 */
public final class Route {

    private static final Switch SWITCH = Switch.of("kinds.route", true);

    /** The turns of the entities, with the first halves of the players. */
    public static final int TURNS = 1;
    /** The second halves of the players. */
    public static final int PLAYERS = 2;
    public static final int TRACKER = 4;
    private static final int ALL = TURNS | PLAYERS | TRACKER;

    /** Ticks until what is in an area is counted again. */
    private static final int AGAIN = 20;
    /** A second half takes about 5 us, a turn of an entity 2 to 3: with less than this, 0.3 ms, the threads are not worth waking. */
    private static final int A_PLAYER = 8;
    private static final int AN_ENTITY = 4;
    private static final int LEAST = Integer.getInteger("weft.route.least", Team.LEAST <= 1 ? 1 : 512);
    /**
     * The tracker alone is worth waking them only from here on. It takes a good microsecond for an entity where 150 players look on. With 380 entities it was 0.34 ms shorter with helpers, and what they had
     * written cost 0.27 again.
     */
    private static final int LEAST_TRACKED = Integer.getInteger("weft.route.leastTracked", 1024);
    /** A place is a fight if one of so many players there was hit by somebody in the last five seconds. */
    private static final int FIGHTS = 8;
    /** One turn of so many calls a plugin now and then, and one thread is faster. */
    private static final int CALLS = 16;
    /** The same for turns that do it in every tick, or for which everybody has to stand still. */
    private static final int STOPS = 100;

    // ---- who listens

    /** Some events, and whether any of them has a listener. */
    private static final class Ears {

        private final String name;
        private final List<HandlerList> lists;
        private final RegisteredListener[][] seen;
        private boolean any;

        private Ears(final String name, final HandlerList... lists) {
            this.name = name;
            this.lists = List.of(lists);
            this.seen = new RegisteredListener[lists.length][];
        }

        /** Nothing reports a new listener, but the list gives another array after every change. Returns whether there was one. */
        private boolean look() {
            boolean changed = false;
            for (int i = 0; i < this.seen.length; ++i) {
                final RegisteredListener[] now = this.lists.get(i).getRegisteredListeners();
                if (now != this.seen[i]) {
                    this.seen[i] = now;
                    changed = true;
                }
            }
            if (changed) {
                this.any = this.isAny();
            }
            return changed;
        }

        private boolean isAny() {
            for (final HandlerList list : this.lists) {
                if (list.getRegisteredListeners().length != 0) {
                    return true;
                }
            }
            return false;
        }

        /** Which plugins listen. */
        @Override
        public String toString() {
            final java.util.Set<String> plugins = new java.util.TreeSet<>();
            for (final HandlerList list : this.lists) {
                for (final RegisteredListener listener : list.getRegisteredListeners()) {
                    plugins.add(listener.getPlugin().getName());
                }
            }
            return this.name + " " + plugins;
        }
    }

    /** What the second halves of players in a fight set off, see {@link PlayerCalls}. */
    private static final Ears OF_PLAYERS = new Ears("players", EntityRegainHealthEvent.getHandlerList(), FoodLevelChangeEvent.getHandlerList(), EntityDamageEvent.getHandlerList(),
        EntityPotionEffectEvent.getHandlerList(), PlayerItemConsumeEvent.getHandlerList());
    /** The turns of what flies there, and the first halves of the players: whom it hits, what they pick up, what changes in their inventories. */
    private static final Ears OF_FIGHTS = new Ears("fights", EntityDamageEvent.getHandlerList(), EntityDeathEvent.getHandlerList(), ProjectileHitEvent.getHandlerList(), PotionSplashEvent.getHandlerList(),
        LingeringPotionSplashEvent.getHandlerList(), EntityPickupItemEvent.getHandlerList(), PlayerAttemptPickupItemEvent.getHandlerList(), PlayerInventorySlotChangeEvent.getHandlerList());
    /** In each turn of a mob that goes somewhere. */
    private static final Ears OF_MOBS = new Ears("mobs", EntityMoveEvent.getHandlerList());
    private static final Ears OF_VEHICLES = new Ears("vehicles", VehicleMoveEvent.getHandlerList(), VehicleUpdateEvent.getHandlerList());
    private static final Ears OF_TRACKER = new Ears("tracker", PlayerTrackEntityEvent.getHandlerList(), PlayerUntrackEntityEvent.getHandlerList());
    /** By the tracker for each player who was hit. */
    private static final Ears OF_HITS = new Ears("hits", PlayerVelocityEvent.getHandlerList());
    private static final Ears[] EARS = {OF_PLAYERS, OF_FIGHTS, OF_MOBS, OF_VEHICLES, OF_TRACKER, OF_HITS};

    /** Another number whenever somebody has begun or stopped to listen. */
    private static int listeners;

    /** Once per tick, before the first {@link #decide}. Who comes later in the tick counts from the next one on: until then his events are called as before, from whatever thread. */
    public static void look() {
        boolean changed = false;
        for (final Ears ears : EARS) {
            changed |= ears.look();
        }
        if (changed) {
            ++listeners;
            if (LOG != 0) {
                com.mojang.logging.LogUtils.getLogger().info("[weft-route] listeners: {}", java.util.Arrays.toString(EARS));
            }
        }
        if (Weft.VERIFY) {
            for (final Ears ears : EARS) {
                Verify.check("kinds.route.heard", ears.any == ears.isAny(), () -> "a listener was missed");
            }
        }
    }

    // ---- of one area

    private int shared = ALL;
    private int countedAt;
    /** {@link #listeners} when it was counted, 0 before. */
    private int countedFor;
    private int turns;
    /** Turns beside which nobody else has one, and how often a team would have to stop for them. */
    private int fences;
    private int stops;
    private int mobs;
    private int vehicles;
    private int flying;
    private int players;
    private int fighters;

    /** Whether this is decided here, for areas that are a part of a level. Else a team is tried out, see {@link Worth}. */
    public static boolean isOn() {
        return SWITCH.on() && !Team.ALWAYS && !Team.ALONE;
    }

    static boolean decides(final Area area) {
        return isOn() && area.ownsLists();
    }

    /** Whether several threads do this kind of work in this tick, in an area that is {@link Area#crowded}. */
    public boolean shares(final int kinds) {
        return (this.shared & kinds) != 0;
    }

    /** Whether the others are there from the beginning of its tick on. What they can do for the chunk loader, the tickets and the chunk packets is too little to wake them only for that. */
    public boolean sharesFront() {
        return this.shares(TURNS | TRACKER);
    }

    /** Another area has joined this one. */
    public void joined() {
        this.countedFor = 0;
    }

    public void shareAll() {
        this.shared = ALL;
    }

    /** About how much faster several threads are. Only to compare it with other areas that could run beside this one. */
    public double gain() {
        return this.shares(TURNS) ? 1.7 : 1.2;
    }

    /** Whether there is enough in the area that something could be shared. */
    public static boolean isLarge(final Area area) {
        return Team.isUsed() && area.ownsLists() && (area.entities().weft$entities().weft$end() >= Team.LEAST || area.players().size() >= PlayerTurns.LEAST || area.tracked().size() >= LEAST_TRACKED);
    }

    /** Whether so little happens in all of these together that nobody has to be woken for them. */
    public static boolean isLittle(final List<Area> areas) {
        long sum = 0L;
        for (int i = 0; i < areas.size(); ++i) {
            final Area area = areas.get(i);
            sum += (long)area.players().size() * A_PLAYER + (long)area.entities().weft$entities().weft$end() * AN_ENTITY;
        }
        return sum < LEAST;
    }

    /**
     * What is shared in this area from now on, until the same tick of the next.
     *
     * @return whether anything is
     */
    public boolean decide(final Area area) {
        final int now = MinecraftServer.currentTick;
        if (this.countedFor != listeners || now - this.countedAt >= AGAIN || now < this.countedAt) {
            this.countedAt = this.countedFor == listeners ? now : now - Math.floorMod(area.id, AGAIN); // not all areas in the same tick
            this.countedFor = listeners;
            this.count(area);
        }
        final int before = this.shared;
        final int entities = area.entities().weft$entities().weft$end();
        final int players = area.players().size();
        this.shared = this.kinds(entities, players, area.tracked().size(), this.isDecided && before != 0);
        this.isDecided = true;
        this.isHeard = this.shared == 0 && size(entities, players) >= LEAST;
        if (LOG != 0) {
            ++this.ticks;
            for (int kind = 0; kind < 3; ++kind) {
                this.sharedTicks[kind] += this.shared >> kind & 1;
            }
            if (this.shared != before || this.ticks % LOG == 0) {
                com.mojang.logging.LogUtils.getLogger().info("[weft-route] {}: {}", area, this.describe());
            }
        }
        return this.shared != 0;
    }

    private boolean isDecided;
    private boolean isHeard;

    /** Whether nothing is shared although there is enough to do: plugins hear it, or it can not run beside anything else. */
    public boolean isHeard() {
        return this.isHeard;
    }

    private static long size(final int entities, final int players) {
        return (entities >= Team.LEAST ? (long)entities * AN_ENTITY : 0L) + (players >= PlayerTurns.LEAST ? (long)players * A_PLAYER : 0L);
    }

    // of all ticks, for the log
    private static long quietTicks;
    private static long heardTicks;
    private static long crowdTicks;
    private static long allTicks;

    /** At the end of the areas of a tick. */
    public static void count(final boolean quiet, final boolean heard, final boolean crowd) {
        if (LOG != 0) {
            quietTicks += quiet ? 1 : 0;
            heardTicks += heard ? 1 : 0;
            crowdTicks += crowd ? 1 : 0;
            if (++allTicks % LOG == 0) {
                com.mojang.logging.LogUtils.getLogger().info("[weft-route] {} ticks: {} with nothing to share, {} with a large area for the server thread alone, {} with a crowd for a team", allTicks, quietTicks,
                    heardTicks, crowdTicks);
            }
        }
    }

    /** @param sharedBefore then a little less is enough, so that one more or less does not wake the threads and send them away again */
    int kinds(final int entities, final int players, final int tracked, final boolean sharedBefore) {
        final boolean turns = entities >= Team.LEAST && !this.areTurnsHeard();
        final boolean halves = players >= PlayerTurns.LEAST && !this.arePlayersHeard();
        final long size = size(turns ? entities : 0, halves ? players : 0);
        final boolean tracks = tracked >= TrackerPass.LEAST && !this.isTrackerHeard();
        final int least = sharedBefore ? LEAST - LEAST / 4 : LEAST;
        if (size < least && !(tracks && tracked >= (sharedBefore ? LEAST_TRACKED - LEAST_TRACKED / 4 : LEAST_TRACKED))) {
            return 0;
        }
        return (turns ? TURNS : 0) | (halves ? PLAYERS : 0) | (tracks ? TRACKER : 0);
    }

    boolean isFight() {
        return this.fighters * FIGHTS > this.players;
    }

    boolean arePlayersHeard() {
        return OF_PLAYERS.any && this.isFight();
    }

    boolean areTurnsHeard() {
        return this.stops > 2 && this.stops * STOPS > this.turns
            || OF_FIGHTS.any && ((this.isFight() ? this.players : 0) + this.flying) * CALLS > this.turns
            || OF_MOBS.any && this.mobs * STOPS > this.turns
            || OF_VEHICLES.any && this.vehicles * STOPS > this.turns;
    }

    boolean isTrackerHeard() {
        return OF_TRACKER.any || OF_HITS.any && this.isFight();
    }

    private void count(final Area area) {
        Team.learnKinds();
        int turns = 0;
        int fences = 0;
        int stops = 0;
        int mobs = 0;
        int vehicles = 0;
        int flying = 0;
        final IteratorSafeOrderedReferenceSet<Entity> list = area.entities().weft$entities();
        int last = -2;
        for (int i = 0, end = list.weft$end(); i < end; ++i) {
            final Entity entity = list.rawGet(i);
            if (entity == null) {
                continue;
            }
            ++turns;
            final Kind kind = Kind.of(entity);
            if (kind.fence || kind.ofPlugin) {
                ++fences;
                stops += i == last + 1 ? 0 : 1; // as Plan.stops
                last = i;
            } else if (kind.group == Kind.PROJECTILE) {
                flying += entity.getDeltaMovement().lengthSqr() != 0.0 ? 1 : 0; // else it is stuck somewhere
            } else if (entity instanceof Mob) {
                ++mobs;
            } else if (kind.group == Kind.VEHICLE) {
                ++vehicles;
            }
        }
        final List<ServerPlayer> players = area.players();
        int fighters = 0;
        for (int i = 0; i < players.size(); ++i) {
            fighters += players.get(i).lastHurtByMob != null ? 1 : 0; // it is forgotten after five seconds
        }
        this.fences = fences;
        this.counted(turns, stops, mobs, vehicles, flying, players.size(), fighters);
    }

    void counted(final int turns, final int stops, final int mobs, final int vehicles, final int flying, final int players, final int fighters) {
        this.turns = turns;
        this.stops = stops;
        this.mobs = mobs;
        this.vehicles = vehicles;
        this.flying = flying;
        this.players = players;
        this.fighters = fighters;
    }

    /** After a pass over the entities: how often the team had to stop. That counts from the next tick on, whatever was counted before. */
    void hadStops(final int stops, final int turns) {
        this.stops = stops;
        this.turns = Math.max(turns, 1);
    }

    // ---- to look at

    /** So many decisions of an area are counted together. It is also written whenever something changes. */
    private static final int LOG = Integer.getInteger("weft.route.log", 0);
    private long ticks;
    private final long[] sharedTicks = new long[3];

    /** For {@code /weft areas} and the log. */
    public String describe() {
        return String.format(Locale.ROOT, "several threads for %s; %d turns, %d alone in %d places, %d mobs, %d vehicles, %d in flight; %d of %d players in a fight; heard: %s%s",
            this.shared == 0 ? "nothing" : ((this.shared & TURNS) != 0 ? "the entities " : "") + ((this.shared & PLAYERS) != 0 ? "the players " : "") + ((this.shared & TRACKER) != 0 ? "the tracker" : ""),
            this.turns, this.fences, this.stops, this.mobs, this.vehicles, this.flying, this.fighters, this.players,
            (this.areTurnsHeard() ? "entities " : "") + (this.arePlayersHeard() ? "players " : "") + (this.isTrackerHeard() ? "tracker" : ""),
            LOG == 0 ? "" : "; of " + this.ticks + " ticks entities " + this.sharedTicks[0] + ", players " + this.sharedTicks[1] + ", tracker " + this.sharedTicks[2]);
    }
}
