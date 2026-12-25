package weft.team;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ReputationEventHandler;
import net.minecraft.world.entity.monster.Vex;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import weft.turn.Links;

/**
 * The {@link Plan} of the entities of a tick list, made from their {@link Cards}: which turn touches whom, in what order, and which thread has it.
 *
 * <p>At the start of a pass none of this is in a cache, so what counts is how many cache lines it reads: the cards, one array of tiles, and an entity only if its card says so.</p>
 */
final class CardPlan extends Plan {

    /** Whether a mob that only looks at others keeps its order with them. If not, it sees them as they are before or after their turns, never in the middle of one. */
    private static final boolean LOOKS = !"false".equals(System.getProperty("weft.team.looks"));
    /** A long range is asked a little farther: others move too. */
    private static final double MOVES = 1.0;
    private static final int STILL_WIDTH = 2 << Cards.UNIT_SHIFT;
    /** Of an interest that more of them match there is no list, whoever has it looks at the tiles. */
    private static final int MANY = 128;

    private Cards cards;
    /** Half of the width of the widest: the middle of a box is in its tile, half of the box can be in the next one. */
    private int widest;
    /** Those that touch nobody and are too wide for the tiles, and their interests. */
    private final Member.Ints wide = new Member.Ints();
    private long wideInterests;
    /** Those with {@link Cards#LOOK}. */
    private final Member.Ints looks = new Member.Ints();
    /** Interests without a list, as many matched them in the last pass. */
    private long common;

    /** For each interest who is one. */
    private int[][] interested = {};
    private final int[] interestedCount = new int[Interests.MOST];
    /** Interests that somebody matches. */
    private long present;
    /** Places of a piece of the second step, as a power of two. */
    private static final int PIECE = 7;
    /** What stands on a card if its turn has begun in this pass. */
    private int pass;

    void prepare(final Cards cards, final int size, final int threads, final double part) {
        this.prepare(size, threads, PIECE, part);
        this.cards = cards;
        this.pass = Team.passes() + 1;
        this.entities = cards.entities;
        this.kinds = cards.kinds;
        if (this.interested.length < Interests.count() || this.interested.length != 0 && this.interested[0].length < size) {
            this.interested = new int[Interests.count()][this.waits.length];
        }
        Arrays.fill(this.interestedCount, 0);
    }

    /** The plan was made before this pass. */
    void renew() {
        this.pass = Team.passes() + 1;
    }

    /** More new ones than that, and the plan is made again. */
    private static final int LATE = 16;
    private int[] reachers = {};
    /** Turns that refer to one of the new ones, and the place of that one. */
    private final Member.Ints referring = new Member.Ints();
    private final Member.Ints referred = new Member.Ints();
    private final List<Entity> known = new ArrayList<>();

    /**
     * Somebody has come into the list since the plan was made. He is at its end, so his turn comes after all others, and the server thread takes it when these are over. The plan only has to know who of
     * the others reaches him: they keep their order for that, as with anybody else.
     *
     * @param end so many places the list has now
     * @return false if the plan has to be made again
     */
    boolean follow(final int end, final int threads) {
        final int first = this.size;
        if (end <= first || end - first > LATE || end > this.waits.length || this.cards.entities != this.entities || this.cards.kinds != this.kinds) {
            return false;
        }
        if (!this.findReferring(first, end)) {
            return false;
        }
        if (this.reachers.length < first + this.referring.size) {
            this.reachers = new int[this.waits.length + this.referring.size];
        }
        boolean linked = false;
        for (int place = first; place < end; ++place) {
            this.loud.how[place] = LoudTurns.FENCE;
            final Entity entity = this.entities[place];
            if (entity == null) {
                continue;
            }
            final int count = this.collect(entity, place, first);
            if (count < 0) {
                return false;
            } else if (count > 1) {
                this.linkMore(this.reachers, count);
                linked = true;
            }
        }
        if (linked) {
            this.leaveOut(threads);
        }
        return true;
    }

    /**
     * Whoever comes into the list does not have to be new in the world: a mob that ticks again as somebody has come near, or a player who is back. Others can still refer to him, from any distance: the
     * same rules as in the second step.
     *
     * @return false if that is not so simple
     */
    private boolean findReferring(final int first, final int end) {
        this.referring.size = this.referred.size = 0;
        boolean seen = false; // nobody looks at players
        boolean hears = false;
        for (int place = first; place < end; ++place) {
            final Entity entity = this.entities[place];
            seen |= entity != null && !(entity instanceof Player);
            hears |= entity instanceof ReputationEventHandler;
        }
        for (int who = 0; who < first; ++who) {
            final Entity entity = this.entities[who];
            if (entity == null || !this.cards.refers(who)) {
                continue;
            } else if (entity instanceof final Projectile projectile) {
                if (hears || this.isAmong(projectile.cachedOwner, first, end)) {
                    return false; // it writes its owner, and those who see a villager that it hits
                }
            } else if (seen && entity instanceof final Mob mob) {
                final LivingEntity target = mob.getTarget();
                if (hears && target instanceof Villager) {
                    return false;
                }
                final Kind kind = this.kinds[who];
                final int state = this.stateOf(who);
                this.known.add(target);
                if (mob.isLeashed()) {
                    this.known.add(mob.getLeashHolder());
                }
                if ((kind.links >>> state & 1) != 0) {
                    Links.of(mob, this.known);
                }
                if (LOOKS && (kind.sees >>> state & 1) != 0) {
                    Links.ofSeen(mob.getBrain(), this.known);
                }
                for (int i = 0; i < this.known.size(); ++i) {
                    final Entity other = this.known.get(i);
                    if (!(other instanceof Player) && this.isAmong(other, first, end)) {
                        final int turn = mob.isPassenger() ? this.placeOf(mob.getRootVehicle()) : who;
                        if (turn < 0) {
                            this.known.clear();
                            return false;
                        }
                        this.referring.add(turn);
                        this.referred.add(other.weft$cardPlace);
                    }
                }
                this.known.clear();
            }
        }
        return true;
    }

    private boolean isAmong(@Nullable final Entity entity, final int first, final int end) {
        return entity != null && entity.weft$cardPlace >= first && entity.weft$cardPlace < end && this.entities[entity.weft$cardPlace] == entity;
    }

    /** Everybody before this place who reaches somebody at another one, or refers to him. -1 if there is somebody of whom that is not so simple. */
    private int collect(final Entity entity, final int place, final int first) {
        final int[] cards = this.cards.cards;
        for (final Entity bound : entity.getRootVehicle().getSelfAndPassengers().toList()) {
            if (bound != entity && this.placeOf(bound) >= 0 && this.placeOf(bound) < first) {
                return -1; // the turn of the one is a part of that of the other
            }
        }
        int count = 0;
        for (int who = 0; who < first; ++who) {
            final Kind kind = this.kinds[who];
            if (this.entities[who] == null) {
                continue;
            } else if (kind.type == Vex.class) {
                return -1; // it looks for what its owner looks for
            }
            final int mode = this.reaches(who, kind, place);
            if (mode < 0) {
                continue;
            } else if (kind.group == Kind.PROJECTILE) {
                return -1; // whoever hits somebody can be loud
            }
            int turn = who;
            if ((cards[(who << Cards.CARD) + Cards.BITS] & Cards.LOOK) != 0 && this.entities[who].isPassenger()) {
                turn = this.placeOf(this.entities[who].getRootVehicle());
                if (turn < 0) {
                    return -1;
                }
            }
            this.reachers[count++] = turn << 1 | mode;
        }
        for (int i = 0; i < this.referring.size; ++i) {
            if (this.referred.values[i] == place) {
                this.reachers[count++] = this.referring.values[i] << 1 | READ;
            }
        }
        return count;
    }

    /** For tests: makes the whole plan as well and says how many turns reach one of the new ones there and were not found by {@link #follow}. */
    static int missedBy(final CardPlan plan, final int end) {
        final CardPlan whole = new CardPlan();
        final Member member = new Member(0);
        whole.prepare(plan.cards, end, 1, 1.0);
        whole.enter(member);
        for (int piece = 0; piece < whole.pieceCount; ++piece) {
            whole.use(piece);
        }
        int missed = 0;
        for (int place = plan.size; place < end; ++place) {
            if (plan.entities[place] == null || whole.resource[place] != place) {
                continue; // everybody in a crowded tile counts as one there
            }
            final int count = plan.collect(plan.entities[place], place, plan.size);
            for (int turn = 0; turn < plan.size; ++turn) {
                final int mode = whole.modeOf(turn, place);
                boolean found = mode < 0;
                for (int i = 0; i < count && !found; ++i) {
                    found = plan.reachers[i] >> 1 == turn && (plan.reachers[i] & 1) >= mode;
                }
                missed += found ? 0 : 1;
            }
        }
        return missed;
    }

    /** Whether somebody writes the other one in his turn, looks at him, or neither: -1. The same rules as in the second step, for a single pair. */
    private int reaches(final int who, final Kind kind, final int other) {
        final int[] cards = this.cards.cards;
        final int at = who << Cards.CARD;
        final int there = other << Cards.CARD;
        final int meets = kind.group == Kind.LIVING && (cards[at + Cards.BITS] & Cards.LOOTS) == 0 ? kind.meets & ~(1 << Kind.ITEM) : kind.meets;
        if ((cards[there + Cards.BITS] & meets) != 0 && this.isWithin(at, there, cards[at + Cards.REACH_X], cards[at + Cards.REACH_Y], cards[at + Cards.REACH_Z])) {
            return WRITE;
        }
        final Kind its = this.kinds[other];
        if (LOOKS && its.group != Kind.PLAYER) {
            final int state = cards[at + Cards.STATE];
            for (long left = kind.wants[state] & its.member; left != 0L; left &= left - 1L) {
                final int index = state * Interests.MOST + Long.numberOfTrailingZeros(left);
                final int range = Cards.high(kind.range[index] + MOVES);
                if (this.isWithin(at, there, range, Cards.high(kind.high[index] + MOVES), range)) {
                    return READ;
                }
            }
        }
        return -1;
    }

    private boolean isWithin(final int at, final int there, final int x, final int y, final int z) {
        final int[] cards = this.cards.cards;
        return cards[there] <= cards[at + Cards.MAX_X] + x && cards[there + Cards.MAX_X] >= cards[at] - x && cards[there + Cards.MIN_Z] <= cards[at + Cards.MAX_Z] + z
            && cards[there + Cards.MAX_Z] >= cards[at + Cards.MIN_Z] - z && cards[there + Cards.MIN_Y] <= cards[at + Cards.MAX_Y] + y && cards[there + Cards.MAX_Y] >= cards[at + Cards.MIN_Y] - y;
    }

    @Override
    void release() {
        // the cards keep them for the next pass, and know who leaves
        this.cards = null;
        this.entities = NOBODY;
    }

    @Override
    int placeOf(final Entity entity) {
        final int place = entity.weft$cardPlace;
        return place >= 0 && place < this.size && this.entities[place] == entity ? place : -1;
    }

    @Override
    int stateOf(final int place) {
        return this.cards.cards[(place << Cards.CARD) + Cards.STATE];
    }

    @Override
    void begins(final int place, final Member member) {
        final int[] cards = this.cards.cards;
        final int at = place << Cards.CARD;
        if (cards[at + Cards.BY] == member.slot) {
            ++member.again;
        } else {
            cards[at + Cards.BY] = member.slot;
        }
        INTS.setOpaque(cards, at + Cards.PASS, this.pass);
    }

    @Override
    boolean hasBegun(final int place) {
        return (int)INTS.getOpaque(this.cards.cards, (place << Cards.CARD) + Cards.PASS) == this.pass;
    }

    // ---- first step

    @Override
    void enter(final Member member) {
        final int size = this.size;
        final int[] cards = this.cards.cards;
        final Entity[] entities = this.entities;
        final Kind[] kinds = this.kinds;
        final int[] resource = this.resource;
        final int[] next = this.next;
        final int[][] interested = this.interested;
        final int[] interestedCount = this.interestedCount;
        final long interests = -1L >>> -Interests.count();
        final long common = this.common;
        this.clear(size);
        this.wide.size = this.looks.size = 0;
        this.wideInterests = 0L;
        int widest = 0;
        for (int i = 0; i < size; ++i) {
            resource[i] = i;
            if (entities[i] == null) {
                continue;
            }
            final Kind kind = kinds[i];
            if (!kind.isSeen()) {
                Kind.of(entities[i]);
            }
            final int at = i << Cards.CARD;
            final byte how = this.loud.of(kind, cards[at + Cards.BITS]);
            if (how != LoudTurns.QUIET) {
                this.loud.how[i] = how;
                if (how == LoudTurns.FENCE) {
                    this.fence(i);
                }
            }
            kind.hasTurn();
            final int minX = cards[at];
            final int maxX = cards[at + Cards.MAX_X];
            final int minZ = cards[at + Cards.MIN_Z];
            final int maxZ = cards[at + Cards.MAX_Z];
            final int width = Math.max(maxX - minX, maxZ - minZ);
            final int group = kind.group;
            if (group == Kind.STILL && width > STILL_WIDTH) {
                this.wide.add(i);
                this.wideInterests |= kind.member;
            } else {
                widest = Math.max(widest, width);
                final int tile = this.makeTile((int)((long)minX + maxX >> 1) >> Cards.TILE_SHIFT, (int)((long)minZ + maxZ >> 1) >> Cards.TILE_SHIFT, member) << TILE;
                final int head = tile + (group == Kind.STILL ? STILL : HEAD);
                next[i] = this.tiles[head] - 1;
                this.tiles[head] = i + 1;
                this.tiles[tile + COUNT] += group == Kind.STILL ? 0 : 1;
            }
            if ((cards[at + Cards.BITS] & Cards.LOOK) != 0) {
                this.looks.add(i);
            }
            if (group != Kind.PLAYER) {
                for (long left = kind.member & interests; left != 0L; left &= left - 1L) {
                    final int interest = Long.numberOfTrailingZeros(left);
                    final int count = interestedCount[interest]++;
                    if ((common >>> interest & 1L) == 0L) {
                        interested[interest][count] = i;
                    }
                }
            }
        }
        this.widest = (widest >> 1) + 1;
        this.joinCrowds(member);
        // who rides is a part of its vehicle
        for (int i = 0; i < this.looks.size; ++i) {
            final int place = this.looks.values[i];
            if (entities[place].isPassenger()) {
                final int vehicle = this.placeOf(entities[place].getRootVehicle());
                resource[place] = vehicle >= 0 ? resource[vehicle] : resource[place];
            }
        }
        long present = 0L;
        for (int i = 0; i < Interests.count(); ++i) {
            present |= interestedCount[i] > 0 ? 1L << i : 0L;
        }
        this.present = LOOKS ? present : 0L;
    }

    // ---- second step

    @Override
    void use(final int piece, final Member member) {
        final int[] cards = this.cards.cards;
        final long present = this.present;
        for (int i = piece << PIECE, end = Math.min(this.size, i + (1 << PIECE)); i < end; ++i) {
            if (this.entities[i] == null) {
                continue;
            }
            final Kind kind = this.kinds[i];
            final int state = cards[(i << Cards.CARD) + Cards.STATE];
            final int bits = cards[(i << Cards.CARD) + Cards.BITS];
            final int first = member.uses;
            final int own = this.resource[i];
            if (own != i) {
                Record.because(Record.OWN);
                add(member, i, own, WRITE);
            }
            if (this.loud.how[i] == LoudTurns.BESIDE && this.loud.aims(i, kind) && !this.mayHit(i, kind)) {
                this.loud.how[i] = LoudTurns.QUIET;
            }
            if (this.loud.how[i] == LoudTurns.FENCE) {
                // everybody waits for it anyway
            } else if ((bits & Cards.LOOK) != 0 || (bits & Cards.ALONE) == 0 && ((kind.links | kind.sees) >>> state & 1) != 0) {
                this.look(i, this.entities[i], own, present, member);
            } else {
                this.touch(i, i, kind, state, own, present, member);
            }
            this.uses(i, piece, first, member.uses - first);
        }
    }

    /** Whoever rides, carries or refers to somebody. */
    private void look(final int turn, final Entity entity, final int own, final long present, final Member member) {
        if (entity.isPassenger()) {
            return; // does nothing in its own turn
        }
        ++member.asked;
        this.touchAndRefer(turn, turn, entity, own, present, member);
        if (entity.isVehicle()) {
            for (final Entity rider : entity.getIndirectPassengers()) {
                final int place = this.placeOf(rider);
                if (place >= 0) {
                    this.touchAndRefer(turn, place, rider, own, present, member);
                } // else it is not in the list, and a turn of its vehicle that touches somebody for it finds out when it does
            }
        }
    }

    private void touchAndRefer(final int turn, final int who, final Entity entity, final int own, final long present, final Member member) {
        final Kind kind = this.kinds[who];
        final int state = this.stateOf(who);
        this.touch(turn, who, kind, state, own, present, member);
        if (entity instanceof final Mob mob) {
            final LivingEntity target = mob.getTarget();
            Record.because(Record.TARGET);
            this.refer(turn, target, READ, own, member);
            if (target instanceof Villager) {
                this.referToWitnesses(turn, target, own, member);
            }
            if (mob instanceof final Vex vex && vex.getOwner() != null) { // it takes the target of its owner and looks at it at once, also one that the owner has found just before
                final int owner = this.placeOf(vex.getOwner());
                if (owner >= 0) {
                    this.touch(turn, owner, this.kinds[owner], this.stateOf(owner), own, present, member);
                    this.refer(turn, vex.getOwner().getTarget(), READ, own, member);
                }
            }
            if (mob.isLeashed()) {
                Record.because(Record.LEASH);
                this.refer(turn, mob.getLeashHolder(), READ, own, member);
            }
            if ((kind.links >>> state & 1) != 0) {
                Links.of(mob, member.known);
            }
            Record.because(Record.BRAIN);
            if (LOOKS && (kind.sees >>> state & 1) != 0) {
                Links.ofSeen(mob.getBrain(), member.known);
            }
            for (int i = 0; i < member.known.size(); ++i) {
                this.refer(turn, member.known.get(i), READ, own, member);
            }
            member.known.clear();
        } else if (entity instanceof final Projectile projectile) {
            Record.because(Record.OWNER);
            this.refer(turn, projectile.cachedOwner, WRITE, own, member); // an ender pearl keeps the chunks of its owner's list
            this.hitVillagers(turn, who, own, present, member);
        }
    }

    /** If a villager dies the others that it sees hear of it, in the turn of whoever has killed it. */
    private void referToWitnesses(final int turn, final LivingEntity villager, final int own, final Member member) {
        Links.ofSeen(villager.getBrain(), member.known);
        Record.because(Record.WITNESS);
        for (int i = 0; i < member.known.size(); ++i) {
            if (member.known.get(i) instanceof ReputationEventHandler) {
                this.refer(turn, member.known.get(i), WRITE, own, member);
            }
        }
        member.known.clear();
    }

    /** The villagers on the way of a projectile. Among very many of them there is no list, and what they hear of each other can come in another order. */
    private void hitVillagers(final int turn, final int who, final int own, final long present, final Member member) {
        final int interest = Interests.indexOf(Villager.class);
        if (interest < 0 || ((present & ~this.common) >>> interest & 1L) == 0L) {
            return;
        }
        final int[] cards = this.cards.cards;
        final int at = who << Cards.CARD;
        final int[] places = this.interested[interest];
        for (int i = 0; i < this.interestedCount[interest]; ++i) {
            final int there = places[i] << Cards.CARD;
            if (cards[there] <= cards[at + Cards.MAX_X] + cards[at + Cards.REACH_X] && cards[there + Cards.MAX_X] >= cards[at] - cards[at + Cards.REACH_X]
                && cards[there + Cards.MIN_Z] <= cards[at + Cards.MAX_Z] + cards[at + Cards.REACH_Z] && cards[there + Cards.MAX_Z] >= cards[at + Cards.MIN_Z] - cards[at + Cards.REACH_Z]
                && cards[there + Cards.MIN_Y] <= cards[at + Cards.MAX_Y] + cards[at + Cards.REACH_Y] && cards[there + Cards.MAX_Y] >= cards[at + Cards.MIN_Y] - cards[at + Cards.REACH_Y]
                && this.entities[places[i]] instanceof final Villager villager) {
                this.referToWitnesses(turn, villager, own, member);
            }
        }
    }

    private void refer(final int turn, final Entity other, final int mode, final int own, final Member member) {
        if (other == null || mode == READ && other instanceof Player) {
            return;
        }
        final int place = this.placeOf(other);
        if (place >= 0 && place != turn && this.resource[place] != own) {
            add(member, turn, this.resource[place], mode);
        }
    }

    /** What an entity can touch in this turn, which is its own or that of its vehicle. */
    private void touch(final int turn, final int who, final Kind kind, final int state, final int own, final long present, final Member member) {
        if (kind.meets != 0) {
            Record.because(Record.MEET);
            this.meet(turn, who, kind.group == Kind.LIVING && (this.cards.cards[(who << Cards.CARD) + Cards.BITS] & Cards.LOOTS) == 0 ? kind.meets & ~(1 << Kind.ITEM) : kind.meets, own, member);
        }
        for (long left = kind.wants[state] & present; left != 0L; left &= left - 1L) {
            Record.because(Record.WANT + Long.numberOfTrailingZeros(left));
            this.want(turn, who, kind, state, Long.numberOfTrailingZeros(left), own, member);
        }
    }

    /** Whoever it can push, hit or pick up. */
    private void meet(final int turn, final int who, final int meets, final int own, final Member member) {
        final int[] cards = this.cards.cards;
        final int[] tiles = this.tiles;
        final int at = who << Cards.CARD;
        final int minX = cards[at] - cards[at + Cards.REACH_X];
        final int maxX = cards[at + Cards.MAX_X] + cards[at + Cards.REACH_X];
        final int minZ = cards[at + Cards.MIN_Z] - cards[at + Cards.REACH_Z];
        final int maxZ = cards[at + Cards.MAX_Z] + cards[at + Cards.REACH_Z];
        final int minY = cards[at + Cards.MIN_Y] - cards[at + Cards.REACH_Y];
        final int maxY = cards[at + Cards.MAX_Y] + cards[at + Cards.REACH_Y];
        final int widest = this.widest;
        final int fromX = minX - widest >> Cards.TILE_SHIFT;
        final int toX = maxX + widest >> Cards.TILE_SHIFT;
        final int fromZ = minZ - widest >> Cards.TILE_SHIFT;
        final int toZ = maxZ + widest >> Cards.TILE_SHIFT;
        if ((toX - fromX + 1L) * (toZ - fromZ + 1L) > this.size) { // very fast: it is sooner done with everybody than with all these tiles
            for (int other = 0; other < this.size; ++other) {
                final int there = other << Cards.CARD;
                if (this.entities[other] != null && this.kinds[other].group != Kind.STILL && (cards[there + Cards.BITS] & meets) != 0 && cards[there] <= maxX && cards[there + Cards.MAX_X] >= minX
                    && cards[there + Cards.MIN_Z] <= maxZ && cards[there + Cards.MAX_Z] >= minZ && cards[there + Cards.MIN_Y] <= maxY && cards[there + Cards.MAX_Y] >= minY && other != turn
                    && this.resource[other] != own) {
                    add(member, turn, this.resource[other], WRITE);
                }
            }
            return;
        }
        for (int z = fromZ; z <= toZ; ++z) {
            for (int x = fromX; x <= toX; ++x) {
                final int tile = this.findTile(x, z);
                if (tile < 0 || this.size + tile == own) {
                    continue;
                }
                for (int other = tiles[(tile << TILE) + HEAD] - 1; other >= 0; other = this.next[other]) {
                    final int there = other << Cards.CARD;
                    if ((cards[there + Cards.BITS] & meets) == 0 || cards[there] > maxX || cards[there + Cards.MAX_X] < minX || cards[there + Cards.MIN_Z] > maxZ
                        || cards[there + Cards.MAX_Z] < minZ || cards[there + Cards.MIN_Y] > maxY || cards[there + Cards.MAX_Y] < minY || other == turn) {
                        continue;
                    }
                    final int resource = this.resource[other];
                    if (resource != own) {
                        add(member, turn, resource, WRITE);
                        if (resource == this.size + tile) {
                            break; // the whole tile
                        }
                    }
                }
            }
        }
    }

    /** Groups that something flying can hit. */
    private static final int TARGETS = 1 << Kind.LIVING | 1 << Kind.PLAYER | 1 << Kind.VEHICLE | 1 << Kind.PROJECTILE | 1 << Kind.OTHER;
    /** So far something can come into the way that is not in it yet, in the units of a card: others move in the same tick, and what flies hits them from 0.3 blocks away. */
    private static final int ASIDE = 1 << Cards.UNIT_SHIFT;

    /** Whether something that flies can hit a block or somebody in this turn. If the answer is wrong it calls the plugins as a quiet turn does. */
    private boolean mayHit(final int place, final Kind kind) {
        final int[] cards = this.cards.cards;
        final int[] tiles = this.tiles;
        final int at = place << Cards.CARD;
        if ((cards[at + Cards.BITS] & Cards.HITS) != 0) {
            return true;
        }
        final int reach = Cards.high(kind.reach) - ASIDE; // on the card it is a part of the way
        final int minX = cards[at] - cards[at + Cards.REACH_X] + reach;
        final int maxX = cards[at + Cards.MAX_X] + cards[at + Cards.REACH_X] - reach;
        final int minZ = cards[at + Cards.MIN_Z] - cards[at + Cards.REACH_Z] + reach;
        final int maxZ = cards[at + Cards.MAX_Z] + cards[at + Cards.REACH_Z] - reach;
        final int minY = cards[at + Cards.MIN_Y] - cards[at + Cards.REACH_Y] + reach;
        final int maxY = cards[at + Cards.MAX_Y] + cards[at + Cards.REACH_Y] - reach;
        final int fromX = minX - this.widest >> Cards.TILE_SHIFT;
        final int toX = maxX + this.widest >> Cards.TILE_SHIFT;
        final int fromZ = minZ - this.widest >> Cards.TILE_SHIFT;
        final int toZ = maxZ + this.widest >> Cards.TILE_SHIFT;
        if ((toX - fromX + 1L) * (toZ - fromZ + 1L) > 64L) { // very fast
            return true;
        }
        for (int z = fromZ; z <= toZ; ++z) {
            for (int x = fromX; x <= toX; ++x) {
                final int tile = this.findTile(x, z);
                for (int other = tile < 0 ? -1 : tiles[(tile << TILE) + HEAD] - 1; other >= 0; other = this.next[other]) {
                    final int there = other << Cards.CARD;
                    if ((cards[there + Cards.BITS] & TARGETS) != 0 && other != place && cards[there] <= maxX && cards[there + Cards.MAX_X] >= minX && cards[there + Cards.MIN_Z] <= maxZ
                        && cards[there + Cards.MAX_Z] >= minZ && cards[there + Cards.MIN_Y] <= maxY && cards[there + Cards.MAX_Y] >= minY) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Whoever it looks for. */
    private void want(final int turn, final int who, final Kind kind, final int state, final int interest, final int own, final Member member) {
        final int[] cards = this.cards.cards;
        final int[] tiles = this.tiles;
        final int at = who << Cards.CARD;
        final int range = Cards.high(kind.range[state * Interests.MOST + interest] + MOVES);
        final int high = Cards.high(kind.high[state * Interests.MOST + interest] + MOVES);
        final int minX = cards[at] - range;
        final int maxX = cards[at + Cards.MAX_X] + range;
        final int minZ = cards[at + Cards.MIN_Z] - range;
        final int maxZ = cards[at + Cards.MAX_Z] + range;
        final int minY = cards[at + Cards.MIN_Y] - high;
        final int maxY = cards[at + Cards.MAX_Y] + high;
        final int count = this.interestedCount[interest];
        final int fromX = minX - this.widest >> Cards.TILE_SHIFT;
        final int toX = maxX + this.widest >> Cards.TILE_SHIFT;
        final int fromZ = minZ - this.widest >> Cards.TILE_SHIFT;
        final int toZ = maxZ + this.widest >> Cards.TILE_SHIFT;
        if ((this.common >>> interest & 1L) == 0L && (toX - fromX + 1) * (toZ - fromZ + 1) * 4 >= count) {
            final int[] places = this.interested[interest];
            for (int i = 0; i < count; ++i) {
                this.see(turn, places[i], own, cards, minX, minY, minZ, maxX, maxY, maxZ, member);
            }
            return;
        }
        for (int z = fromZ; z <= toZ; ++z) {
            for (int x = fromX; x <= toX; ++x) {
                final int tile = this.findTile(x, z);
                if (tile < 0) {
                    continue;
                }
                if (this.size + tile != own) {
                    this.seeAll(tiles[(tile << TILE) + HEAD] - 1, interest, turn, own, cards, minX, minY, minZ, maxX, maxY, maxZ, member);
                }
                this.seeAll(tiles[(tile << TILE) + STILL] - 1, interest, turn, own, cards, minX, minY, minZ, maxX, maxY, maxZ, member);
            }
        }
        if ((this.wideInterests >>> interest & 1L) != 0L) {
            for (int i = 0; i < this.wide.size; ++i) {
                if ((this.kinds[this.wide.values[i]].member >>> interest & 1L) != 0L) {
                    this.see(turn, this.wide.values[i], own, cards, minX, minY, minZ, maxX, maxY, maxZ, member);
                }
            }
        }
    }

    private void seeAll(final int first, final int interest, final int turn, final int own, final int[] cards, final int minX, final int minY, final int minZ, final int maxX, final int maxY,
                        final int maxZ, final Member member) {
        for (int other = first; other >= 0; other = this.next[other]) {
            final Kind kind = this.kinds[other];
            if ((kind.member >>> interest & 1L) != 0L && kind.group != Kind.PLAYER) {
                this.see(turn, other, own, cards, minX, minY, minZ, maxX, maxY, maxZ, member);
            }
        }
    }

    private void see(final int turn, final int other, final int own, final int[] cards, final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ,
                     final Member member) {
        final int there = other << Cards.CARD;
        if (cards[there] <= maxX && cards[there + Cards.MAX_X] >= minX && cards[there + Cards.MIN_Z] <= maxZ && cards[there + Cards.MAX_Z] >= minZ && cards[there + Cards.MIN_Y] <= maxY
            && cards[there + Cards.MAX_Y] >= minY && other != turn && this.resource[other] != own) {
            add(member, turn, this.resource[other], READ);
        }
    }

    // ---- third step

    @Override
    void link(final Member member, final int threads) {
        this.linkUses(member);
        long common = 0L;
        for (int i = 0; i < Interests.count(); ++i) {
            common |= this.interestedCount[i] > MANY ? 1L << i : 0L;
        }
        this.common = common;
        this.share(this.cards.order, this.cards.ordered, threads);
    }
}
