package weft.team;

import ca.spottedleaf.moonrise.common.list.IteratorSafeOrderedReferenceSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.entity.EntityTickList;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import weft.turn.Links;

/**
 * What a {@link Plan} has to know of every entity of a tick list: a card of one half of a cache line for each, side by side. The entities themselves lie anywhere in memory, and to
 * walk to all of them cost more than the plan.
 *
 * <p>Who runs a turn writes the card when it is over, with everything still at hand. So the cards are up to date when the next pass begins, but for those that somebody has
 * written since: a player who has moved, a mob that was hit. {@link Entity#weft$cards} is set as long as the card is right, and {@link weft.area.Gate#writes} reports the first
 * change with {@link #stale}. Those are read again.</p>
 *
 * <p>A card has the index of its entity in the list. When the list closes its gaps the cards move with it.</p>
 */
public final class Cards {

    /** Numbers on a card. */
    static final int CARD = 4; // as a power of two
    static final int MIN_X = 0;
    static final int MIN_Y = 1;
    static final int MIN_Z = 2;
    static final int MAX_X = 3;
    static final int MAX_Y = 4;
    static final int MAX_Z = 5;
    /** So far beyond its box it can write others: its reach and its way. */
    static final int REACH_X = 6;
    static final int REACH_Y = 7;
    static final int REACH_Z = 8;
    /** A bit for the group of its class, and those below. */
    static final int BITS = 9;
    /** The state of a mob in its next turn, see {@link Kind}. */
    static final int STATE = 13;
    /** Its tile, so that numbers near each other are places near each other. */
    static final int TILE = 10;
    /** Who has run its last turn, and in which pass that began. Not for the plan: only because this line is in the cache of that thread anyway. */
    static final int BY = 11;
    static final int PASS = 12;

    /** It rides or carries somebody, or refers to somebody: the plan has to look at the entity itself. */
    static final int LOOK = 1 << 8;
    /** It picks up items, or may leave some in its next turn. */
    static final int LOOTS = 1 << 10;
    /** Of a mob whose {@link Kind#links} are asked for in this state: there are none. */
    static final int ALONE = 1 << 9;
    /** A plugin has given it something that runs in its turn, or it carries somebody of one. */
    static final int OF_PLUGIN = 1 << 11;
    /** Something that flies: a block is in its way in the next turn. */
    static final int HITS = 1 << 12;

    /** Places are kept in 1/64 of a block, rounded so that the box only grows. That is enough for the whole world. */
    static final int UNIT_SHIFT = 6;
    static final double UNITS = 1 << UNIT_SHIFT;
    /** From a place to its tile of 8 x 8 blocks. */
    static final int TILE_SHIFT = UNIT_SHIFT + 3;

    private IteratorSafeOrderedReferenceSet<Entity> list;
    /** So many places have a card or nobody. */
    int size;
    /** Null where nobody is any more. */
    Entity[] entities = {};
    Kind[] kinds = {};
    int[] cards = {};
    /** All places with somebody, sorted by tile. */
    int[] order = {};
    int ordered;
    /** False if turns have run without anybody writing cards. */
    private boolean valid;

    private int[] stale = new int[64];
    private int staleCount;
    private boolean gaps;
    private int linksLearned;
    /** Changes with everything that a plan could see. Not while turns run. */
    int version;
    /** The same changes by reason: cards that say something else, somebody gone, links learned, gaps closed, new ones. To look at. */
    final int[] reasons = new int[5];

    // counted
    long written;
    long refreshed;

    Cards(final IteratorSafeOrderedReferenceSet<Entity> list) {
        this.list = list;
    }

    static Cards of(final EntityTickList list) {
        if (list.weft$cards == null) {
            list.weft$cards = new Cards(list.weft$entities());
        }
        return list.weft$cards;
    }

    // ---- what others report

    /** Something was written that is on the card of this entity, or somebody is about to. Any thread that may write the entity. */
    public static void stale(final Entity entity) {
        if (unsettled) {
            Team.beforeWrite(); // it may be one of those whose cards another thread is writing at this moment. Only afterwards it is known whether it has one
        }
        final Cards cards = entity.weft$cards;
        if (cards != null) {
            Team.beforeWrite();
            entity.weft$cards = null;
            cards.add(entity);
        }
    }

    /** From the moment when the main thread offers the plan until the other thread has written the cards of those that had changed: they do not tell that they are written again. */
    public static volatile boolean unsettled;

    private synchronized void add(final Entity entity) {
        if (!this.valid) {
            return;
        }
        if (this.staleCount == this.stale.length) {
            this.stale = Arrays.copyOf(this.stale, this.staleCount * 2);
        }
        this.stale[this.staleCount++] = entity.weft$cardPlace;
    }

    /** The entity is not in the list any more. Nobody may be kept in memory for that. */
    public void removed(final Entity entity) {
        Team.beforeWrite();
        entity.weft$cards = null;
        final int place = entity.weft$cardPlace;
        if (Team.isRunning(this)) {
            this.gaps = true; // it has its place until the pass is over
        } else if (place >= 0 && place < this.size && this.entities[place] == entity) {
            this.entities[place] = null;
            ++this.version;
            ++this.reasons[1];
        }
    }

    /** The turns run without a team: nobody writes cards. */
    void forget() {
        if (this.valid) {
            Team.beforeWrite();
            this.valid = false;
            ++this.version;
            this.staleCount = 0;
            Arrays.fill(this.left, 0, this.leftCount, null);
            this.leftCount = 0;
            this.size = this.ordered = 0;
            Arrays.fill(this.entities, null);
        }
    }

    /** The list is not used any more. Whoever was in it and has not been written since still points to this, for as long as he lives: nobody else may be kept by that. */
    public void end() {
        this.forget();
        this.list = new IteratorSafeOrderedReferenceSet<>();
        this.entities = new Entity[0];
        this.kinds = new Kind[0];
        this.cards = new int[0];
        this.order = new int[0];
        this.size = this.ordered = 0;
    }

    /** The pass is over, and everybody still has the place in the list that he had when it began. */
    void endPass() {
        if (this.gaps) {
            this.gaps = false;
            for (int i = 0; i < this.size; ++i) {
                if (this.entities[i] != null && this.list.rawGet(i) == null) {
                    this.entities[i] = null;
                }
            }
        }
    }

    // ---- before a pass, by the main thread

    /** Brings the cards up to date. Nobody writes an entity of the list meanwhile. */
    void update() {
        this.isAsBefore();
        this.sort();
    }

    /** The same if the turns have not run since the last time. Whether all cards are as they were then: if not, {@link #update} has to follow. */
    boolean isAsBefore() {
        final int before = this.version;
        this.finishAhead();
        this.refresh(false);
        return this.version == before;
    }

    /** Main thread: the same for a plan that is made beside it. The cards of most of those that somebody has written are left to {@link #finishAhead}. */
    void beginAhead() {
        this.finishAhead();
        this.refresh(true);
    }

    /** Whoever makes the plan. While blocks change, nobody is there who flies: only the main thread knows what is in his way. */
    void finishAhead() {
        for (; this.leftCount != 0; this.left[--this.leftCount] = null) {
            final Entity entity = this.left[this.leftCount - 1];
            final int place = this.placeOf(entity);
            if (place >= 0) {
                this.renew(entity, place);
            }
        }
    }

    private Entity[] left = new Entity[64];
    private int leftCount;

    private void renew(final Entity entity, final int place) {
        final boolean referred = this.refers(place); // the card does not say to whom, and that can be another one now
        final int now = this.write(entity, place) | referred | this.refers(place) ? 1 : 0;
        this.version += now;
        this.reasons[0] += now;
        ++this.refreshed;
    }

    private void refresh(final boolean leaves) {
        this.valid = true;
        final int size = this.list.weft$end();
        if (size > this.entities.length) {
            this.grow(size);
        }
        for (int i = 0; i < this.staleCount; ++i) {
            final int place = this.stale[i];
            final Entity entity = place < this.size ? this.entities[place] : null;
            if (entity == null) {
                continue;
            }
            if (leaves && this.kinds[place].group != Kind.PROJECTILE) {
                if (this.leftCount == this.left.length) {
                    this.left = Arrays.copyOf(this.left, this.leftCount * 2);
                }
                this.left[this.leftCount++] = entity;
            } else {
                this.renew(entity, place);
            }
        }
        this.staleCount = 0;
        if (this.linksLearned != Kind.linksLearned) { // nobody has looked for them when the cards were written
            this.linksLearned = Kind.linksLearned;
            ++this.version;
            ++this.reasons[2];
            for (int at = BITS; at < this.size << CARD; at += 1 << CARD) {
                this.cards[at] &= ~ALONE;
            }
        }
        this.follow(size);
    }

    /** Whether the plan has to ask the entity itself. */
    boolean refers(final int place) {
        final int bits = this.cards[(place << CARD) + BITS];
        final Kind kind = this.kinds[place];
        return (bits & LOOK) != 0 || (bits & ALONE) == 0 && ((kind.links | kind.sees) >>> this.cards[(place << CARD) + STATE] & 1) != 0;
    }

    private void grow(final int size) {
        final int capacity = Math.max(1024, size + (size >> 1));
        this.entities = Arrays.copyOf(this.entities, capacity);
        this.kinds = Arrays.copyOf(this.kinds, capacity);
        this.cards = Arrays.copyOf(this.cards, capacity << CARD);
        this.order = Arrays.copyOf(this.order, capacity);
    }

    /** The list has lost some of its entities, may have closed the gaps, and has new ones at its end. The others have kept their order. */
    private void follow(final int size) {
        final Entity[] entities = this.entities;
        final int before = this.size;
        int place = 0;
        while (place < before && place < size && this.list.rawGet(place) == entities[place]) {
            ++place;
        }
        if (place == before && place == size) {
            return;
        }
        ++this.version;
        int old = place;
        boolean moved = false;
        for (; place < size; ++place) {
            final Entity entity = this.list.rawGet(place);
            if (entity == null) {
                if (old == place && old < before) {
                    ++old; // a gap that has not been closed
                }
                entities[place] = null;
                continue;
            }
            int from = old;
            while (from < before && entities[from] != entity) {
                ++from;
            }
            if (from >= before || from < place) {
                break; // from here on all are new
            }
            if (from != place) {
                moved = true;
                this.move(from, place);
            }
            old = from + 1;
        }
        if (moved || place < before) {
            ++this.reasons[3];
            this.reorder(place);
        }
        this.reasons[4] += size > place ? 1 : 0;
        for (; place < size; ++place) {
            final Entity entity = this.list.rawGet(place);
            entities[place] = entity;
            if (entity != null) {
                entity.weft$cardPlace = place;
                this.kinds[place] = Kind.of(entity);
                this.cards[(place << CARD) + BY] = -1;
                this.cards[(place << CARD) + MAX_X] = Integer.MIN_VALUE; // so that it is written
                this.write(entity, place);
                this.order[this.ordered++] = place;
            }
        }
        for (int i = size; i < before; ++i) {
            entities[i] = null;
        }
        this.size = size;
    }

    private void move(final int from, final int to) {
        final Entity entity = this.entities[from];
        this.entities[to] = entity;
        this.kinds[to] = this.kinds[from];
        System.arraycopy(this.cards, from << CARD, this.cards, to << CARD, 1 << CARD);
        entity.weft$cardPlace = to;
    }

    /** All places below this one, in any order: {@link #sort} does the rest. */
    private void reorder(final int end) {
        this.ordered = 0;
        for (int i = 0; i < end; ++i) {
            if (this.entities[i] != null) {
                this.order[this.ordered++] = i;
            }
        }
        final int[] order = this.order;
        final int[] cards = this.cards;
        final long[] keys = new long[this.ordered];
        for (int i = 0; i < keys.length; ++i) {
            keys[i] = (long)cards[(order[i] << CARD) + TILE] << 32 | order[i];
        }
        Arrays.sort(keys);
        for (int i = 0; i < keys.length; ++i) {
            order[i] = (int)keys[i];
        }
    }

    /** Hardly anybody has left its tile since the last pass. Those who are gone are left out. Reads all cards, and most of them are in the caches of other cores. */
    void sort() {
        final int[] order = this.order;
        final int[] cards = this.cards;
        int sorted = 0;
        int before = Integer.MIN_VALUE;
        for (int i = 0, end = this.ordered; i < end; ++i) {
            final int place = order[i];
            if (this.entities[place] == null) {
                continue;
            }
            final int tile = cards[(place << CARD) + TILE];
            int to = sorted++;
            if (tile >= before) {
                order[to] = place;
                before = tile;
                continue;
            }
            for (; to > 0 && cards[(order[to - 1] << CARD) + TILE] > tile; --to) {
                order[to] = order[to - 1];
            }
            order[to] = place;
        }
        this.ordered = sorted;
    }

    // ---- one card

    /** The place of an entity in the list, or -1 if it was not there before the pass. */
    int placeOf(final Entity entity) {
        final int place = entity.weft$cardPlace;
        return place >= 0 && place < this.size && this.entities[place] == entity ? place : -1;
    }

    /** Whoever has written the entity, or the main thread before a pass. Whether anything is different. */
    boolean write(final Entity entity, final int place) {
        final Kind kind = this.kinds[place];
        final AABB box = entity.getBoundingBox();
        final Vec3 way = entity.getDeltaMovement();
        final int[] cards = this.cards;
        final int at = place << CARD;
        final int state = kind.stateOf(entity);
        boolean changed = cards[at + STATE] != state;
        cards[at + STATE] = state;
        final int minX = low(box.minX);
        final int minY = low(box.minY);
        final int minZ = low(box.minZ);
        final int maxX = high(box.maxX);
        final int maxY = high(box.maxY);
        final int maxZ = high(box.maxZ);
        final int bits = 1 << kind.group | (hasToLook(entity) ? LOOK : 0) | (isNearItems(entity) ? LOOTS : 0) | (((kind.links | kind.sees) >>> state & 1) != 0 && (!(entity instanceof final Mob mob) || refersToNobody(mob, kind.sees >>> state & 1)) ? ALONE : 0)
            | (weft.lane.PluginTurns.needsMain(entity) ? OF_PLUGIN : 0) | (kind.group == Kind.PROJECTILE && hits(entity, box, way) ? HITS : 0);
        final int reachX = reach(kind, way.x);
        final int reachY = reach(kind, way.y);
        final int reachZ = reach(kind, way.z);
        // most of them are as before, and then their cache line can stay where it is
        if ((cards[at + REACH_X] ^ reachX | cards[at + REACH_Y] ^ reachY | cards[at + REACH_Z] ^ reachZ | cards[at + BITS] ^ bits) != 0) {
            cards[at + REACH_X] = reachX;
            cards[at + REACH_Y] = reachY;
            cards[at + REACH_Z] = reachZ;
            cards[at + BITS] = bits;
            changed = true;
        }
        if ((cards[at] ^ minX | cards[at + MIN_Y] ^ minY | cards[at + MIN_Z] ^ minZ | cards[at + MAX_X] ^ maxX | cards[at + MAX_Y] ^ maxY | cards[at + MAX_Z] ^ maxZ) != 0) {
            cards[at] = minX;
            cards[at + MIN_Y] = minY;
            cards[at + MIN_Z] = minZ;
            cards[at + MAX_X] = maxX;
            cards[at + MAX_Y] = maxY;
            cards[at + MAX_Z] = maxZ;
            cards[at + TILE] = tile((int)((long)minX + maxX >> 1) >> TILE_SHIFT, (int)((long)minZ + maxZ >> 1) >> TILE_SHIFT);
            changed = true;
        }
        entity.weft$cards = this;
        return changed;
    }

    /** Whether there is something solid where it flies in its next turn. What is at a place that is not loaded nobody knows, so that counts too. */
    private static boolean hits(final Entity entity, final AABB box, final Vec3 way) {
        if (entity instanceof final net.minecraft.world.entity.projectile.AbstractArrow arrow && arrow.isInGround()) {
            return false; // it stays where it is
        }
        final int minX = Mth.floor(box.minX + Math.min(0.0, way.x) - NEAR);
        final int maxX = Mth.floor(box.maxX + Math.max(0.0, way.x) + NEAR);
        final int minY = Mth.floor(box.minY + Math.min(0.0, way.y) - NEAR);
        final int maxY = Mth.floor(box.maxY + Math.max(0.0, way.y) + NEAR);
        final int minZ = Mth.floor(box.minZ + Math.min(0.0, way.z) - NEAR);
        final int maxZ = Mth.floor(box.maxZ + Math.max(0.0, way.z) + NEAR);
        if ((maxX - (long)minX + 1L) * (maxY - (long)minY + 1L) * (maxZ - (long)minZ + 1L) > 96L || !(entity.level() instanceof final ServerLevel level)) {
            return true;
        }
        for (int z = minZ; z <= maxZ; ++z) {
            for (int x = minX; x <= maxX; ++x) {
                final LevelChunk chunk = level.weft$chunk(x >> 4, z >> 4);
                if (chunk == null) {
                    return true;
                }
                for (int y = minY; y <= maxY; ++y) {
                    final BlockState state = chunk.getBlockState(x, y, z);
                    if (!state.isAir() && !state.moonrise$emptyCollisionShape()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** What gravity adds to the way, and a little more. */
    private static final double NEAR = 0.1;

    private static final ThreadLocal<List<Entity>> KNOWN = ThreadLocal.withInitial(ArrayList::new);

    private static boolean refersToNobody(final Mob mob, final int sees) {
        final List<Entity> known = KNOWN.get();
        if (Links.refersToSomebody(mob, known)) {
            return false;
        } else if (sees == 0) {
            return true;
        }
        Links.ofSeen(mob.getBrain(), known);
        boolean nobody = true;
        for (int i = 0; i < known.size() && nobody; ++i) {
            final Entity other = known.get(i);
            nobody = other instanceof Player || other == mob || other.isRemoved();
        }
        known.clear();
        return nobody;
    }

    private static int low(final double value) {
        return (int)Math.floor(value * UNITS);
    }

    static int high(final double value) {
        return (int)Math.ceil(value * UNITS);
    }

    /** At most two million blocks, so that a place of the world and this always fit into a number: a plugin can give any speed. */
    private static int reach(final Kind kind, final double way) {
        return Math.min(high(kind.reach + Math.abs(way)), 1 << 27);
    }

    private static boolean hasToLook(final Entity entity) {
        if (entity.isPassenger() || entity.isVehicle()) {
            return true;
        }
        if (entity instanceof final Mob mob) {
            return mob.getTarget() != null && !(mob.getTarget() instanceof Player) || mob.isLeashed();
        }
        return entity instanceof final Projectile projectile && (projectile.ownerUUID != null || projectile.cachedOwner != null); // it finds its owner at any time
    }

    /** The bits of both numbers in turns. */
    static int tile(final int x, final int z) {
        return spread(x) | spread(z) << 1;
    }

    private static int spread(final int number) {
        int bits = number + 0x4000 & 0x7FFF; // the world has more tiles, then two far apart have the same number
        bits = (bits | bits << 8) & 0x00FF00FF;
        bits = (bits | bits << 4) & 0x0F0F0F0F;
        bits = (bits | bits << 2) & 0x33333333;
        return (bits | bits << 1) & 0x55555555;
    }

    // ---- check

    /** What is on the card of an entity and should not be, or null. */
    @Nullable
    /**
     * Whether it matters if the turns of the items around it come before or after its own. What a mob drops when it dies can be taken in by a stack that looks for others in the same tick, so it
     * counts for every mob that something is just hurting.
     */
    private static boolean isNearItems(final Entity entity) {
        return entity instanceof final Mob mob && (mob.canPickUpLoot() || mob.invulnerableTime > 0 || mob.getRemainingFireTicks() > 0 || mob.fallDistance > 3.0F || mob.isDeadOrDying()
            || mob instanceof final net.minecraft.world.entity.animal.Chicken chicken && chicken.eggTime <= 1);
    }

    String compare(final int place) {
        final Entity entity = this.entities[place];
        final Kind kind = this.kinds[place];
        final AABB box = entity.getBoundingBox();
        final Vec3 way = entity.getDeltaMovement();
        final int at = place << CARD;
        final int[] cards = this.cards;
        if (entity.weft$cardPlace != place || kind != Kind.of(entity)) {
            return "place";
        }
        if (cards[at + STATE] != kind.stateOf(entity)) {
            return "state" + Kind.stateName(cards[at + STATE]) + " for" + Kind.stateName(kind.stateOf(entity));
        }
        if (cards[at] != low(box.minX) || cards[at + MIN_Y] != low(box.minY) || cards[at + MIN_Z] != low(box.minZ) || cards[at + MAX_X] != high(box.maxX)
            || cards[at + MAX_Y] != high(box.maxY) || cards[at + MAX_Z] != high(box.maxZ)) {
            return "box";
        }
        if (cards[at + REACH_X] != reach(kind, way.x) || cards[at + REACH_Y] != reach(kind, way.y) || cards[at + REACH_Z] != reach(kind, way.z)) {
            return "way";
        }
        if ((cards[at + BITS] & ALONE) != 0 && entity instanceof final Mob mob && !refersToNobody(mob, kind.sees >>> cards[at + STATE] & 1)) {
            return "links";
        }
        if ((cards[at + BITS] & LOOTS) == 0 && isNearItems(entity)) {
            return "loot";
        }
        return (cards[at + BITS] & LOOK) != 0 == hasToLook(entity) ? null : "relations";
    }
}
