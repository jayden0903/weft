package weft.entity;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.area.Area;
import weft.area.Cause;
import weft.area.Gate;
import weft.state.AreaState;
import weft.state.Shared;
import weft.state.TurnState;
import weft.area.Here;
import weft.team.PlayerTurns;
import weft.team.Team;

/**
 * The positions of a level's players in flat arrays, in list order. The nearest player is found by position alone, and only that
 * player is asked whether he counts (alive, no spectator...); Paper asks all of them, for every mob, every tick.
 *
 * <p>The player list tells when it changed, {@link Entity#setPosRaw} reports every move. Nothing else is stored.</p>
 *
 * <p>While several areas tick, each has {@link Slots} of its own ({@link AreaState#players}) with a {@link DistanceClock} of its own: its players are where they are
 * now, all others are where they were at the front. So a mob in land where nobody is finds the nearest player as in Paper, and what it finds does not depend on which area was
 * faster. Only who counts (dead, spectator) is asked of the player himself.</p>
 */
public final class PlayerIndex {

    public static final Switch SWITCH = Switch.of("players", true);
    /** Searches look at the cells around the place instead of all players. */
    public static final Switch CELLS = Switch.of("playercells", true);
    /** Packets for everybody near a place, see {@link #receivers}. */
    public static final Switch RECEIVERS = Switch.of("receivers", true);

    private final Players list = new Players();
    private Slots slots = Slots.EMPTY;
    private final DistanceClock clock = new DistanceClock();
    /** Players among the entities of the level. */
    private int tracked;

    // while several areas tick
    @Nullable
    private ServerLevel level;
    /** Where everybody was at the front. Replaced if the list changes. */
    @Nullable
    private volatile Slots front;
    /** The slots of areas that have been used since the front. */
    private final ConcurrentLinkedQueue<Slots> views = new ConcurrentLinkedQueue<>();
    private boolean listChanged;
    /** Somebody has moved whose way no area has counted, because he was in land that is not loaded. */
    private boolean cameFromNowhere;
    /** Of the list, when the slots of the areas were emptied the last time. */
    private int usedVersion;

    @Nullable
    public static PlayerIndex create() {
        return SWITCH.enabled() ? new PlayerIndex() : null;
    }

    /** {@code ServerLevel.players} */
    public List<ServerPlayer> list() {
        return this.list;
    }

    /** Before the entity loop. */
    public void nextInterval() {
        this.clock.nextInterval();
    }

    /** @param change 1 for a player that became an entity of the level, -1 for one that left */
    public void tracked(final int change) {
        this.tracked += change;
    }

    /** Whether the predicate has no side effects, so that it does not matter for how many players it runs. */
    public static boolean isPure(@Nullable final Predicate<Entity> predicate) {
        return predicate == EntitySelector.PLAYER_AFFECTS_SPAWNING || predicate == EntitySelector.NO_SPECTATORS
            || predicate == EntitySelector.NO_CREATIVE_OR_SPECTATOR || predicate == null;
    }

    /**
     * The current positions, or null if Paper's loop has to be used.
     *
     * @param players what the level uses as its player list right now
     */
    @Nullable
    public Slots slots(final List<?> players) {
        if (Shared.isShared()) {
            return this.view(TurnState.now().area);
        }
        if (players != this.list) {
            return null; // a plugin replaced the list
        }
        Slots slots = this.slots;
        if (slots.version != this.list.version()) {
            if (!TickThread.isTickThread()) {
                return null;
            }
            Gate.outside(Cause.INDEX);
            slots = this.rebuild();
        }
        return slots.usable ? slots : null;
    }

    // ---- while several areas tick

    /** Server thread at the front, before the areas start. */
    public void front(final ServerLevel level) {
        this.level = level;
        this.views.clear();
        this.listChanged = false;
        this.cameFromNowhere = false;
        this.clock.nextInterval();
        final Slots slots = SWITCH.on() ? this.slots(this.list) : null;
        if (slots == null) {
            this.front = null;
            return;
        }
        final Slots front = new Slots(this, slots.version, slots.players.length, this.clock);
        slots.cells(); // so that no area has to do without them
        front.copy(slots);
        this.front = front;
    }

    /** Server thread, when all areas are done. */
    public void back() {
        boolean reset = this.cameFromNowhere;
        for (final Slots view : this.views) {
            reset |= this.clock.join(view.clock);
            view.source = null;
        }
        if (this.listChanged || this.usedVersion != this.list.version()) { // else the same players are in there in the next tick
            for (final AreaState area : this.level.weft$areaStates) {
                if (area.players != null) {
                    Arrays.fill(area.players.players, null); // keeps nobody in memory
                }
            }
            this.usedVersion = this.list.version();
        }
        if (reset) {
            this.clock.reset(this.slots.players.length);
        } else {
            this.clock.nextInterval();
        }
        this.views.clear();
        this.front = null;
        if (this.listChanged) {
            this.listChanged = false;
            this.release();
        }
    }

    /** What an area sees. Null outside of an area: then Paper's loop has to decide. */
    @Nullable
    private Slots view(@Nullable final AreaState area) {
        final Slots front = this.front;
        if (area == null || front == null || area.level != this.level) {
            return null;
        }
        Slots view = area.players;
        if (view == null || view.source != front) {
            view = this.makeView(area, front, view);
        }
        return view.usable ? view : null;
    }

    private Slots makeView(final AreaState area, final Slots front, @Nullable final Slots before) {
        final boolean listChanged = before != null && before.source != null && before.source.round == front.round;
        final DistanceClock clock = before == null ? new DistanceClock() : before.clock;
        final Slots view = before != null && before.players.length == front.players.length ? before : new Slots(this, front.version, front.players.length, clock);
        view.copy(front);
        view.source = front;
        if (listChanged) {
            // the area has begun already: its own players are not where they were at the front
            for (int i = 0; i < view.players.length; ++i) {
                final ServerPlayer player = view.players[i];
                if (player != null && isIn(player, area)) { // where the others are now depends on how far their threads are
                    view.x[i] = player.getX();
                    view.y[i] = player.getY();
                    view.z[i] = player.getZ();
                }
            }
            clock.reset(view.players.length);
        } else {
            clock.follow(front.clock, view.players.length);
            if (front.changed) {
                clock.reset(view.players.length); // what the mobs of this area remember are places in the list before it changed
            }
            this.views.add(view);
        }
        area.players = view;
        return view;
    }

    private static boolean isIn(final ServerPlayer player, @Nullable final AreaState area) {
        final Area own = player.weft$area;
        return own != null && own.current().areaState() == area;
    }

    /** Before the player's position changes. By the thread of his area, or by the server thread while that is at rest. */
    private void moved(final Slots live, final int index, final double x, final double y, final double z) {
        final ServerPlayer player = live.players[index];
        final AreaState area = AreaState.at(this.level, Mth.floor(live.x[index]) >> 4, Mth.floor(live.z[index]) >> 4);
        live.x[index] = x;
        live.y[index] = y;
        live.z[index] = z;
        final Slots front = this.front;
        if (area == null || front == null) {
            this.cameFromNowhere = true;
            return; // the others see it at the next front
        }
        final Slots view = area.players != null && area.players.source == front ? area.players : this.makeView(area, front, area.players);
        final int slot = view.indexOf(player, index);
        if (slot >= 0) {
            view.clock.moved(slot, view.distance(slot, x, y, z));
            view.x[slot] = x;
            view.y[slot] = y;
            view.z[slot] = z;
        }
    }

    /** The list has changed while several areas tick. Under the lock of the level's tables. */
    public void listChanged() {
        final Slots before = this.front;
        this.listChanged = true;
        if (before == null) {
            return;
        }
        final Slots front = new Slots(this, this.list.version(), this.list.size(), before.clock);
        front.round = before.round;
        front.changed = true;
        front.usable = !this.list.leaked;
        for (int i = 0; i < front.players.length; ++i) {
            final ServerPlayer player = this.list.get(i);
            if (player == null || !player.weft$classInfo.plainPlayer()) {
                front.usable = false;
                continue;
            }
            front.players[i] = player;
            front.allServerClasses &= player.weft$classInfo.serverClass();
            front.allValid &= player.valid;
            final int known = before.indexOf(player, i);
            front.x[i] = known < 0 ? player.getX() : before.x[known];
            front.y[i] = known < 0 ? player.getY() : before.y[known];
            front.z[i] = known < 0 ? player.getZ() : before.z[known];
        }
        this.front = front;
    }

    // ----

    /**
     * The players of the level who stand nearer to a place than this, in the order of the server's list, for a packet that goes
     * to all of them.
     *
     * @param online the list of the server, whose players Paper asks for their level and place one by one
     * @return null if Paper's loop has to be used
     */
    public ServerPlayer @Nullable [] receivers(final ServerLevel level, final OnlinePlayers online, final double x, final double y, final double z, final double radius) {
        final Slots slots = TickThread.isTickThread() ? level.weft$playerSlots(null) : null;
        if (slots == null) {
            return null;
        }
        Order known = slots.order;
        if (known == null || known.online != online.version()) {
            slots.order = known = this.order(level, online, slots);
        }
        final int[] order = known.order;
        final int[] places = known.places;
        if (order == null) {
            return null;
        }
        final double squared = radius * radius;
        final int[] around = slots.around(x, z, Math.abs(radius));
        final ServerPlayer inTurn = PlayerTurns.inTurn(); // sees himself where he is right now
        // first their places in the order
        int[] found = Slots.NONE;
        int size = 0;
        for (int i = 0, end = around == null ? order.length : around.length; i < end; ++i) {
            final int place = around == null ? i : places[around[i]];
            if (place >= 0 && (inTurn != null && slots.players[order[place]] == inTurn ? inTurn.distanceToSqr(x, y, z) : slots.squared(order[place], x, y, z)) < squared) {
                if (size == found.length) {
                    found = Arrays.copyOf(found, Math.max(16, size * 2));
                }
                found[size++] = place;
            }
        }
        if (around != null && size > 1) {
            Arrays.sort(found, 0, size);
        }
        final ServerPlayer[] receivers = new ServerPlayer[size];
        for (int i = 0; i < size; ++i) {
            receivers[i] = slots.players[order[found[i]]];
        }
        if (Weft.VERIFY) {
            final List<ServerPlayer> expected = new ArrayList<>();
            for (final ServerPlayer player : online) {
                Vec3 at = player.position();
                final Vec3 stands = inTurn == null && !Team.isBeforeTurns() || player == inTurn ? null : player.weft$stands; // asked after his position
                if (stands != null) {
                    at = stands;
                }
                final double dx = x - at.x;
                final double dy = y - at.y;
                final double dz = z - at.z;
                if (player.level().dimension() == level.dimension() && dx * dx + dy * dy + dz * dz < radius * radius) {
                    expected.add(player);
                }
            }
            Verify.check("receivers", expected.equals(Arrays.asList(receivers)), () -> expected + " and " + Arrays.toString(receivers));
        }
        return receivers;
    }

    /**
     * For {@link #receivers}. Never changed, so that all areas can use the one of the front.
     *
     * @param online the version of the server's list
     * @param order  the slots in the order of the server's list. Null if somebody from there is missing here
     * @param places where a slot is in {@code order}, or -1
     */
    private record Order(int online, int @Nullable [] order, int @Nullable [] places) {
    }

    /** Finds out which players of the server's list are in this level, and whether the level's list has all of them. */
    private Order order(final ServerLevel level, final OnlinePlayers online, final Slots slots) {
        final int version = online.version();
        final Order nobody = new Order(version, null, null);
        if (slots.source != null && slots.source.changed) {
            return nobody; // the players know their places in the list as it was before
        }
        final Slots live = slots.source == null ? slots : this.slots;
        final int[] order = new int[slots.players.length];
        final int[] places = new int[order.length];
        Arrays.fill(places, -1); // plugins have players who are not in the server's list
        int size = 0;
        for (final ServerPlayer player : online) {
            if (player.level().dimension() == level.dimension()) {
                final Slot slot = player.weft$playerSlot;
                if (slot == null || slot.slots != live || slots.players[slot.index] != player || places[slot.index] >= 0) {
                    return nobody;
                }
                places[slot.index] = size;
                order[size++] = slot.index;
            }
        }
        return new Order(version, Arrays.copyOf(order, size), places);
    }

    private Slots rebuild() {
        this.release();
        final Slots slots = new Slots(this, this.list.version(), this.list.size(), this.clock);
        slots.usable = !this.list.leaked;
        for (int i = 0; i < slots.players.length; ++i) {
            final ServerPlayer player = this.list.get(i);
            if (player == null || !player.weft$classInfo.plainPlayer()) {
                slots.usable = false;
                continue;
            }
            final Slot other = player.weft$playerSlot;
            if (other != null && (other.slots == slots || other.slots.isCurrent())) {
                // twice in this list, or at the same time in that of another level: only one slot can follow him
                slots.usable = false;
                other.slots.usable = false;
                continue;
            }
            slots.players[i] = player;
            slots.allServerClasses &= player.weft$classInfo.serverClass();
            slots.allValid &= player.valid;
            player.weft$playerSlot = new Slot(slots, i);
            slots.x[i] = player.getX();
            slots.y[i] = player.getY();
            slots.z[i] = player.getZ();
        }
        this.clock.reset(slots.players.length);
        return this.slots = slots;
    }

    /** Also keeps players that left from being held in memory by a level that nobody asks any more. */
    private void release() {
        for (final ServerPlayer player : this.slots.players) {
            if (player != null && player.weft$playerSlot != null && player.weft$playerSlot.slots == this.slots) {
                player.weft$playerSlot = null;
            }
        }
        this.slots = Slots.EMPTY;
    }

    private final class Players extends ArrayList<ServerPlayer> {

        /** Changes that modCount does not count. */
        private int replaced;
        /** Somebody has a view that can replace elements without this list noticing. */
        private boolean leaked;

        /** Both parts only grow, so equal sums mean that nothing changed. */
        private int version() {
            return this.modCount + this.replaced;
        }

        @Override
        public boolean remove(final Object player) {
            final boolean removed = super.remove(player);
            if (Shared.isShared()) {
                if (player instanceof final ServerPlayer left) {
                    left.weft$playerSlot = null; // the slots of the others are in use, see listChanged
                }
            } else {
                PlayerIndex.this.release();
            }
            return removed;
        }

        @Override
        public ServerPlayer set(final int index, final ServerPlayer player) {
            ++this.replaced;
            return super.set(index, player);
        }

        @Override
        public void sort(final Comparator<? super ServerPlayer> order) {
            super.sort(order);
            ++this.replaced;
        }

        @Override
        public void replaceAll(final UnaryOperator<ServerPlayer> operator) {
            super.replaceAll(operator);
            ++this.replaced;
        }

        @Override
        public List<ServerPlayer> subList(final int from, final int to) {
            this.leaked = true;
            ++this.replaced;
            return super.subList(from, to);
        }
    }

    /** Where the position of one player is kept, see {@link Entity#weft$playerSlot}. */
    public static final class Slot {

        private final Slots slots;
        private final int index;

        private Slot(final Slots slots, final int index) {
            this.slots = slots;
            this.index = index;
        }

        public void moved(final double x, final double y, final double z) {
            final ServerPlayer inTurn = PlayerTurns.inTurn();
            if (inTurn != null && inTurn == this.slots.players[this.index]) {
                return; // see settle
            }
            this.write(x, y, z);
        }

        /** At the end of a player's turn in a team: where he stands now. Most of the time that is where he was before. Block entities that run beside the turns still find him there. */
        public void settle(final double x, final double y, final double z) {
            if (x != this.slots.x[this.index] || y != this.slots.y[this.index] || z != this.slots.z[this.index]) {
                Team.beforeLeaving();
                this.write(x, y, z);
            }
        }

        /** Where he stood before a turn that somebody else runs right now. */
        public net.minecraft.core.BlockPos standsAt() {
            return net.minecraft.core.BlockPos.containing(this.slots.x[this.index], this.slots.y[this.index], this.slots.z[this.index]);
        }

        private void write(final double x, final double y, final double z) {
            Area.marksChange(this.slots.players[this.index]);
            if (Shared.isShared()) {
                synchronized (this.slots.owner) { // two vehicles of one area can carry players at the same time
                    this.slots.owner.moved(this.slots, this.index, x, y, z);
                }
                return;
            }
            this.slots.clock.moved(this.index, this.slots.distance(this.index, x, y, z));
            this.slots.x[this.index] = x;
            this.slots.y[this.index] = y;
            this.slots.z[this.index] = z;
        }
    }

    /**
     * In which cell of 16 by 16 blocks each player was at one moment. Never changed: players who have moved since then are
     * found because a search looks farther by the way that any of them can have made ({@link DistanceClock}).
     */
    private static final class Cells {

        private static final int SHIFT = 4;
        private static final int SIZE = 1 << SHIFT;
        /**
         * With fewer players it is faster to look at all of them: that takes 130 ns for 200 players, and the cells 90 ns if the
         * players stand close together, but 260 ns if they are 400 blocks apart.
         */
        private static final int WORTH = Integer.getInteger("weft.playercells.min", 256);
        /** Farther than so many cells {@link Slots#nearest} does not look, but at all players. */
        private static final int RINGS = 3;
        /** After such a way of the fastest player the cells are made again. */
        private static final double OUTDATED = 8.0;

        private final double since;
        private final int mask;
        /** Where the slots of a bucket start in {@link #slots}. Cells far from each other can share a bucket. */
        private final int[] starts;
        private final int[] slots;
        private final int[] x;
        private final int[] z;

        private Cells(final Slots players) {
            final int size = players.x.length;
            players.clock().nextInterval(); // from now on
            this.since = players.clock().start();
            this.mask = Integer.highestOneBit(size) * 4 - 1;
            this.starts = new int[this.mask + 2];
            this.slots = new int[size];
            this.x = new int[size];
            this.z = new int[size];
            final int[] buckets = new int[size];
            for (int i = 0; i < size; ++i) {
                this.x[i] = Mth.floor(players.x[i]) >> SHIFT;
                this.z[i] = Mth.floor(players.z[i]) >> SHIFT;
                buckets[i] = this.bucket(this.x[i], this.z[i]);
                ++this.starts[buckets[i] + 1];
            }
            for (int i = 0; i <= this.mask; ++i) {
                this.starts[i + 1] += this.starts[i];
            }
            final int[] next = this.starts.clone();
            for (int i = 0; i < size; ++i) {
                this.slots[next[buckets[i]]++] = i;
            }
        }

        private int bucket(final int x, final int z) {
            final int hash = x * 73856093 ^ z * 19349663;
            return (hash ^ hash >>> 15) & this.mask;
        }
    }

    /** The players of one version of the list. */
    public static final class Slots {

        public static final int NOBODY = -1;
        /** Paper's loop has to decide. */
        public static final int UNKNOWN = -2;

        private static final Slots EMPTY = new Slots(null, -1, 0, null);
        private static final int[] NONE = {};

        private final @Nullable PlayerIndex owner;
        private final int version;
        @Nullable
        private final DistanceClock clock;
        /** In the slots of an area: the front they were made from. */
        @Nullable
        private Slots source;
        /** Which front this is, or was made from. */
        private int round;
        /** The list has changed since the front. */
        private boolean changed;
        private boolean usable;
        /** No player object belongs to a plugin class. */
        public boolean allServerClasses = true;
        private boolean allValid = true;
        private final ServerPlayer[] players;
        private final double[] x;
        private final double[] y;
        private final double[] z;
        @Nullable
        private Cells cells;
        @Nullable
        private volatile Order order;

        private Slots(@Nullable final PlayerIndex owner, final int version, final int size, @Nullable final DistanceClock clock) {
            this.owner = owner;
            this.version = version;
            this.clock = clock;
            this.players = new ServerPlayer[size];
            this.x = new double[size];
            this.y = new double[size];
            this.z = new double[size];
        }

        private void copy(final Slots from) {
            this.usable = from.usable;
            this.allServerClasses = from.allServerClasses;
            this.allValid = from.allValid;
            this.cells = from.cells; // still right: the clock goes on from the one they were made with
            this.order = from.order;
            this.round = from.source == null && from.round == 0 ? MinecraftServer.currentTick : from.round;
            final int size = this.players.length;
            System.arraycopy(from.players, 0, this.players, 0, size);
            System.arraycopy(from.x, 0, this.x, 0, size);
            System.arraycopy(from.y, 0, this.y, 0, size);
            System.arraycopy(from.z, 0, this.z, 0, size);
        }

        private int indexOf(final ServerPlayer player, final int likely) {
            if (likely < this.players.length && this.players[likely] == player) {
                return likely;
            }
            for (int i = 0; i < this.players.length; ++i) {
                if (this.players[i] == player) {
                    return i;
                }
            }
            return -1;
        }

        private boolean isCurrent() {
            return this.owner != null && this.owner.slots == this && this.version == this.owner.list.version();
        }

        @Nullable
        public ServerPlayer player(final int slot) {
            return slot < 0 ? null : this.players[slot];
        }

        public int size() {
            return this.players.length;
        }

        public DistanceClock clock() {
            return this.clock;
        }

        double distance(final int slot, final double x, final double y, final double z) {
            final double dx = this.x[slot] - x;
            final double dy = this.y[slot] - y;
            final double dz = this.z[slot] - z;
            return Math.sqrt(dx * dx + dy * dy + dz * dz);
        }

        /** The distance from the closest player, spectators as well, to this box. Infinite without players. */
        public double distanceToBox(final double minX, final double minY, final double minZ, final double maxX, final double maxY, final double maxZ) {
            double closest = Double.POSITIVE_INFINITY;
            for (int i = 0; i < this.x.length; ++i) {
                final double dx = Math.max(Math.max(minX - this.x[i], this.x[i] - maxX), 0.0);
                final double dy = Math.max(Math.max(minY - this.y[i], this.y[i] - maxY), 0.0);
                final double dz = Math.max(Math.max(minZ - this.z[i], this.z[i] - maxZ), 0.0);
                closest = Math.min(closest, dx * dx + dy * dy + dz * dz);
            }
            return Math.sqrt(closest);
        }

        /** Whether these are exactly the players among the entities of the level. */
        boolean isEverybodyIn(final ServerLevel level) {
            if (!this.allValid || this.owner.tracked != this.players.length) {
                return false;
            }
            for (final ServerPlayer player : this.players) {
                if (player.level() != level) {
                    return false;
                }
            }
            return true;
        }

        /** The current cells, or null if it is better to look at all players. */
        @Nullable
        private Cells cells() {
            if (this.x.length < Cells.WORTH || !CELLS.on()) {
                return null;
            }
            Cells cells = this.cells;
            if (cells == null || !(this.clock.now() - cells.since < Cells.OUTDATED)) {
                if (this.source != null || Shared.isShared() || !TickThread.isTickThread()) {
                    return null; // an area has those of the front, and its clock must keep the interval in which the front made it
                }
                this.cells = cells = new Cells(this);
            }
            return cells;
        }

        /**
         * The first of the nearest players, without two of them.
         *
         * @param distance the caller does not need players who are farther away, no limit if negative
         * @return a slot; {@link #NOBODY}: nobody within the distance; {@link #UNKNOWN}: nobody within the cells that were looked at
         */
        private int nearestInCells(final Cells cells, final double x, final double y, final double z, final double distance, final int without0, final int without1) {
            if (!(Math.abs(x) < 1.0e8 && Math.abs(z) < 1.0e8)) {
                return UNKNOWN;
            }
            final int cellX = Mth.floor(x) >> Cells.SHIFT;
            final int cellZ = Mth.floor(z) >> Cells.SHIFT;
            final double inX = x - (cellX << Cells.SHIFT);
            final double inZ = z - (cellZ << Cells.SHIFT);
            // how far away the players of the next cells are at least
            double reach = Math.min(Math.min(inX, Cells.SIZE - inX), Math.min(inZ, Cells.SIZE - inZ))
                - (this.clock.now() - cells.since) - DistanceClock.SLACK;
            double best = Double.POSITIVE_INFINITY;
            int found = NOBODY;
            for (int ring = 0; ring <= Cells.RINGS; ++ring) {
                for (int dz = -ring; dz <= ring; ++dz) {
                    final int step = dz == -ring || dz == ring || ring == 0 ? 1 : 2 * ring;
                    for (int dx = -ring; dx <= ring; dx += step) {
                        final int bucket = cells.bucket(cellX + dx, cellZ + dz);
                        for (int i = cells.starts[bucket], end = cells.starts[bucket + 1]; i < end; ++i) {
                            final int slot = cells.slots[i];
                            final double squared = this.squared(slot, x, y, z);
                            if ((squared < best || squared == best && slot < found) && slot != without0 && slot != without1) {
                                best = squared;
                                found = slot;
                            }
                        }
                    }
                }
                if (reach > 0.0 && (best < reach * reach || distance >= 0.0 && reach > distance)) {
                    return found;
                }
                reach += Cells.SIZE;
            }
            return UNKNOWN;
        }

        /**
         * The slots of all players who can be within a horizontal distance of this place, in order, and perhaps some others.
         *
         * @return null if it is better to look at all players
         */
        private int @Nullable [] around(final double x, final double z, final double distance) {
            final Cells cells = distance < 256.0 && Math.abs(x) < 1.0e8 && Math.abs(z) < 1.0e8 ? this.cells() : null;
            if (cells == null) {
                return null;
            }
            final double reach = distance + (this.clock.now() - cells.since) + DistanceClock.SLACK;
            final int minX = Mth.floor(x - reach) >> Cells.SHIFT;
            final int maxX = Mth.floor(x + reach) >> Cells.SHIFT;
            final int minZ = Mth.floor(z - reach) >> Cells.SHIFT;
            final int maxZ = Mth.floor(z + reach) >> Cells.SHIFT;
            if ((maxX - minX + 1) * (maxZ - minZ + 1) * 2 > this.x.length) {
                return null;
            }
            int[] found = NONE;
            int size = 0;
            for (int cellZ = minZ; cellZ <= maxZ; ++cellZ) {
                for (int cellX = minX; cellX <= maxX; ++cellX) {
                    final int bucket = cells.bucket(cellX, cellZ);
                    for (int i = cells.starts[bucket], end = cells.starts[bucket + 1]; i < end; ++i) {
                        final int slot = cells.slots[i];
                        if (cells.x[slot] == cellX && cells.z[slot] == cellZ) {
                            if (size == found.length) {
                                found = Arrays.copyOf(found, Math.max(16, size * 2));
                            }
                            found[size++] = slot;
                        }
                    }
                }
            }
            if (size != found.length) {
                found = Arrays.copyOf(found, size);
            }
            if (size > 1) {
                Arrays.sort(found);
            }
            return found;
        }

        /**
         * The slot Paper's loop would pick: the first of the nearest players for whom the predicate holds.
         *
         * <p>If the nearest of all players passes, he is also the nearest among those who pass. If he does not, the same is
         * true for the others without him.</p>
         *
         * <p>Three rejected players are {@link #UNKNOWN}.</p>
         *
         * @param distance  only players nearer than this, no limit if negative
         * @param predicate one that {@link #isPure}
         */
        public int nearest(final double x, final double y, final double z, final double distance, @Nullable final Predicate<Entity> predicate) {
            int rejected0 = -1;
            int rejected1 = -1;
            final Cells cells = this.cells();
            for (int attempt = 0; attempt < 3; ++attempt) {
                int slot = cells == null ? UNKNOWN : this.nearestInCells(cells, x, y, z, distance, rejected0, rejected1);
                if (slot == NOBODY) {
                    return NOBODY; // within the distance
                }
                if (slot == UNKNOWN) {
                    slot = this.nearestOfAll(x, y, z, rejected0, rejected1);
                }
                if (slot < 0) {
                    return attempt == this.x.length ? NOBODY : UNKNOWN; // unknown: a distance that is infinite or NaN
                }
                if (!(distance < 0.0 || this.squared(slot, x, y, z) < distance * distance)) {
                    return NOBODY;
                }
                if (predicate == null || predicate.test(this.players[slot])) {
                    return slot;
                }
                rejected1 = rejected0;
                rejected0 = slot;
            }
            return this.source != null ? this.search(x, y, z, distance, predicate) : UNKNOWN;
        }

        /** Paper's loop, but with the positions that this area sees. */
        private int search(final double x, final double y, final double z, final double distance, @Nullable final Predicate<Entity> predicate) {
            double best = -1.0;
            int slot = NOBODY;
            for (int i = 0; i < this.players.length; ++i) {
                if (predicate == null || predicate.test(this.players[i])) {
                    final double dx = this.x[i] - x;
                    final double dy = this.y[i] - y;
                    final double dz = this.z[i] - z;
                    final double squared = dx * dx + dy * dy + dz * dz;
                    if ((distance < 0.0 || squared < distance * distance) && (best == -1.0 || squared < best)) {
                        best = squared;
                        slot = i;
                    }
                }
            }
            return slot;
        }

        /** The same operations as in {@code Entity.distanceToSqr}. */
        private double squared(final int slot, final double x, final double y, final double z) {
            final double dx = this.x[slot] - x;
            final double dy = this.y[slot] - y;
            final double dz = this.z[slot] - z;
            return dx * dx + dy * dy + dz * dz;
        }

        private int nearestOfAll(final double x, final double y, final double z, final int without0, final int without1) {
            final double[] xs = this.x;
            final double[] ys = this.y;
            final double[] zs = this.z;
            double best = Double.POSITIVE_INFINITY;
            int found = NOBODY;
            for (int i = 0; i < xs.length; ++i) {
                final double dx = xs[i] - x;
                final double dy = ys[i] - y;
                final double dz = zs[i] - z;
                final double squared = dx * dx + dy * dy + dz * dz;
                if (squared < best && i != without0 && i != without1) {
                    best = squared;
                    found = i;
                }
            }
            return found;
        }

        /** {@code ServerEntityGetter.getNearestEntity} for the players, without those beyond the limit of {@link Targeting#limit}. */
        @Nullable
        public ServerPlayer nearestTarget(
            final double limit, final TargetingConditions conditions, final ServerLevel level, final LivingEntity source,
            final double x, final double y, final double z
        ) {
            final double sourceX = source.getX();
            final double sourceY = source.getY();
            final double sourceZ = source.getZ();
            double nearest = -1.0;
            ServerPlayer target = null;
            final int[] around = this.around(sourceX, sourceZ, Math.sqrt(limit) + DistanceClock.SLACK);
            for (int next = 0, size = around == null ? this.players.length : around.length; next < size; ++next) {
                final int i = around == null ? next : around[next];
                final double dx = sourceX - this.x[i];
                final double dy = sourceY - this.y[i];
                final double dz = sourceZ - this.z[i];
                if (dx * dx + dy * dy + dz * dz > limit) {
                    continue;
                }
                final ServerPlayer player = this.players[i];
                if (conditions.test(level, source, player)) {
                    final double squared = player.distanceToSqr(x, y, z);
                    if (nearest == -1.0 || squared < nearest) {
                        nearest = squared;
                        target = player;
                    }
                }
            }
            return target;
        }

        /** Only with {@link Weft#VERIFY}. In the slots of an area the players of all others are where they were at the front. */
        public void verifyPositions() {
            int wrong = -1;
            for (int i = 0; i < this.players.length; ++i) {
                final ServerPlayer player = this.players[i];
                if (this.source != null && !isIn(player, TurnState.now().area)) {
                    continue;
                }
                if (player.getX() != this.x[i] || player.getY() != this.y[i] || player.getZ() != this.z[i]) {
                    wrong = i;
                }
            }
            final int slot = wrong;
            Verify.check("players.position", slot < 0, () -> this.players[slot] + ": " + this.x[slot] + ", " + this.y[slot] + ", " + this.z[slot]);
        }
    }
}
