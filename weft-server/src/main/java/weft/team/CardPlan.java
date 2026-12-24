package weft.team;

import java.util.Arrays;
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
                this.refer(turn, mob.getLeashHolder(), READ, own, member);
            }
            if ((kind.links >>> state & 1) != 0) {
                Links.of(mob, member.known);
            }
            if (LOOKS && (kind.sees >>> state & 1) != 0) {
                Links.ofSeen(mob.getBrain(), member.known);
            }
            for (int i = 0; i < member.known.size(); ++i) {
                this.refer(turn, member.known.get(i), READ, own, member);
            }
            member.known.clear();
        } else if (entity instanceof final Projectile projectile) {
            this.refer(turn, projectile.cachedOwner, WRITE, own, member); // an ender pearl keeps the chunks of its owner's list
            this.hitVillagers(turn, who, own, present, member);
        }
    }

    /** If a villager dies the others that it sees hear of it, in the turn of whoever has killed it. */
    private void referToWitnesses(final int turn, final LivingEntity villager, final int own, final Member member) {
        Links.ofSeen(villager.getBrain(), member.known);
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
            this.meet(turn, who, kind.group == Kind.LIVING && (this.cards.cards[(who << Cards.CARD) + Cards.BITS] & Cards.LOOTS) == 0 ? kind.meets & ~(1 << Kind.ITEM) : kind.meets, own, member);
        }
        for (long left = kind.wants[state] & present; left != 0L; left &= left - 1L) {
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
