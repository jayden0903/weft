package weft.team;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The {@link Plan} of the second halves of players' turns: two of them keep their order if they can push each other, or if there is something that both can pick up or push.
 *
 * <p>There are no queues. Each player has a box that is a little larger than what he can touch, and he waits for those before him whose boxes meet his.</p>
 */
public final class PlayerPlan extends Plan {

    /** A player picks up what is within one block. So far apart two of them have nothing in common. */
    private static final double APART = 2.25;
    /** Of that, for the body alone: what gravity adds, and a little more. */
    private static final double BODY = 0.25;
    /** What is within reach of a body besides that. */
    private static final double REACH = (APART - BODY) * 0.5;
    /** So far something can move a player before his turn begins. */
    private static final double MOVED = 1.0;
    /** Two players who only reach the same air need no order. */
    private static final Switch AIR = Switch.of("team.playersAir", true);
    /** What is around the players of a tile is looked up once, and most players are left out there: they matter only to those whom they can push. */
    private static final Switch FEW = Switch.of("team.playersFew", true);
    /** All threads look at the players, not only the main one. */
    private static final Switch LOOKS = Switch.of("team.playersLook", true);
    /** The longest rows of turns first. */
    private static final Switch DEEP = Switch.of("team.playersDeep", true);
    /** Rows are as long as their turns take, and not as many as there are. The longest ones go to whoever is free first, and not to the thread that has them in its share. */
    static final Switch COST = Switch.of("team.playersCost", true);
    /** Nanoseconds of one step of {@link #costs}, as a power of two, and the most steps of a turn. */
    private static final int COST_SHIFT = 12;
    private static final int MOST_COST = 64;
    /** Shorter rows than that stay in the shares. */
    private static final int LEAST_ROW = 8;
    /** With so little health somebody may die in his turn, and leave something that others can take at once. */
    private static final float FEW_HEARTS = 10.0F;
    /** Numbers of a box. */
    public static final int BOX = 6;
    /** Places of a piece of the second step, as a power of two. Players are few, and each of them is looked at for long. */
    private static final int PIECE = 3;

    private Round round;
    private byte[] states = {};
    private int[] order = {};
    /** A little more than the box in which the turn can touch something. */
    private double[] boxes = {};
    private double[] xs = {};
    private double[] zs = {};
    /** By place: 1 if there is something that he and another one can reach. Written while the plan is made. */
    private byte[] shares = {};
    private boolean air;
    /** By place: how long the row of turns one after the other is from this one on, in steps of {@link #costs}. */
    private int[] depth = {};
    /** By place: how long the turn takes. One for each if {@link #COST} is off. */
    private int[] costs = {};
    private boolean isWeighed;
    private boolean deep;
    /** How far the box of any of them reaches from his middle. */
    private double widest;
    /** Farther than that it is not worth it to look around a whole tile. */
    private static final double WIDE = 8.0;
    private static final double HIGHEST = 1.0E7;
    /** By tile, null as long as nobody has asked. */
    private Around[] arounds = {};
    private boolean few;
    /** By place: 1 if the turn waits until {@link Round#before} is over. Written while the plan is made. */
    private byte[] waitsForMain = {};
    private boolean holds;
    /** Everybody who does. */
    private final Member.Ints held = new Member.Ints();
    /** Of the turns for the main thread, which comes later than the others. */
    private double part;

    void prepare(final Round round, final int size, final int threads, final double part) {
        this.prepare(size, threads, PIECE, part);
        this.round = round;
        this.holds = round.before() != null;
        this.held.size = 0;
        this.isWeighed = COST.on();
        this.part = part;
        if (this.entities.length < size) {
            final int capacity = this.waits.length;
            this.entities = new Entity[capacity];
            this.kinds = new Kind[capacity];
            this.states = new byte[capacity];
            this.order = new int[capacity];
            this.boxes = new double[capacity * BOX];
            this.xs = new double[capacity];
            this.zs = new double[capacity];
            this.shares = new byte[capacity];
            this.depth = new int[capacity];
            this.costs = new int[capacity];
            this.waitsForMain = new byte[capacity];
            for (int i = 0; i < capacity; ++i) {
                this.order[i] = i;
            }
        }
    }

    @Override
    void release() {
        Arrays.fill(this.entities, 0, Math.min(this.size, this.entities.length), null);
        Arrays.fill(this.arounds, null);
        this.round = null;
    }

    @Override
    int placeOf(final Entity entity) {
        final int place = entity.weft$turnPlace;
        return place >= 0 && place < this.size && this.entities[place] == entity ? place : -1;
    }

    @Override
    int stateOf(final int place) {
        return this.states[place];
    }

    @Override
    void begins(final int place, final Member member) {
        INTS.setOpaque(this.begun, place, 1);
    }

    @Override
    boolean hasBegun(final int place) {
        return (int)INTS.getOpaque(this.begun, place) != 0;
    }

    @Override
    int looks() {
        return LOOKS.on() ? this.pieceCount : 0;
    }

    @Override
    void look(final int piece) {
        for (int i = piece << PIECE, end = Math.min(this.size, i + (1 << PIECE)); i < end; ++i) {
            final Entity entity = this.round.at(i);
            this.entities[i] = entity;
            entity.weft$turnPlace = i;
            this.costs[i] = this.isWeighed && entity instanceof final net.minecraft.server.level.ServerPlayer player ? 1 + Math.min(player.weft$turnCost >> COST_SHIFT, MOST_COST) : 1;
            this.kinds[i] = Kind.known(entity);
            box(this.boxes, i, entity);
            this.xs[i] = entity.getX();
            this.zs[i] = entity.getZ();
            if (this.holds) {
                this.asksToWait(i);
            }
        }
    }

    /** Whether he waits for the main thread. What that does can bring something to him, or move him. */
    private void asksToWait(final int place) {
        final boolean waits = this.round.isHeld(place, this.boxes);
        this.waitsForMain[place] = (byte)(waits ? 1 : 0);
        if (waits) {
            final int at = place * BOX;
            for (int side = 0; side < BOX; side += 2) {
                this.boxes[at + side] -= MOVED;
                this.boxes[at + side + 1] += MOVED;
            }
        }
    }

    private boolean isHeld(final int place) {
        return this.holds && this.waitsForMain[place] != 0;
    }

    /** Those who wait until {@link Round#before} is over, besides for each other. */
    @Override
    Member.Ints held() {
        return this.held;
    }

    @Override
    void enter(final Member member) {
        this.clear(this.size);
        this.widest = 0.0;
        this.air = AIR.on();
        this.sharing.clear();
        Arrays.fill(this.shares, 0, this.size, (byte)0);
        if (!LOOKS.on()) {
            for (int piece = 0; piece < this.pieceCount; ++piece) {
                this.look(piece);
            }
        }
        for (int i = 0; i < this.size; ++i) {
            this.resource[i] = i;
            if (this.kinds[i] == null) {
                this.kinds[i] = Kind.of(this.entities[i]);
            }
            final Kind kind = this.kinds[i];
            this.states[i] = 0; // only mobs have others
            if (kind.fence || kind.ofPlugin) {
                this.loud.how[i] = LoudTurns.FENCE;
                this.fence(i);
            } else if (this.loud.on && this.round.isLoud(i)) {
                this.loud.how[i] = LoudTurns.BESIDE;
            }
            this.enterBox(i);
            final int tile = this.makeTile(Mth.floor(this.xs[i]) >> 3, Mth.floor(this.zs[i]) >> 3, member) << TILE;
            this.next[i] = this.tiles[tile + HEAD] - 1;
            this.tiles[tile + HEAD] = i + 1;
        }
        this.few = this.air && this.widest <= WIDE && FEW.on();
        if (this.few && this.arounds.length < this.tiles.length >> TILE) {
            this.arounds = new Around[this.tiles.length >> TILE];
        }
    }

    /** Entered: a little more than the box in which the turn can touch something. If two of these meet, the players keep their order. */
    private void enterBox(final int place) {
        final double[] boxes = this.boxes;
        final int at = place * BOX;
        final double x = this.xs[place];
        final double z = this.zs[place];
        this.widest = Math.max(this.widest, Math.max(Math.max(x - boxes[at], boxes[at + 1] - x), Math.max(z - boxes[at + 2], boxes[at + 3] - z)));
    }

    /** Writes the box of an entity into the {@link #BOX} numbers of its place. */
    public static void box(final double[] boxes, final int place, final Entity entity) {
        AABB box = entity.getBoundingBox();
        if (entity.isPassenger()) { // he picks up what his vehicle touches
            box = box.minmax(entity.getVehicle().getBoundingBox()).minmax(entity.getRootVehicle().getBoundingBox());
        }
        final Vec3 way = entity.getDeltaMovement();
        final double half = APART * 0.5;
        final int at = place * BOX;
        boxes[at] = box.minX - half - Math.abs(way.x);
        boxes[at + 1] = box.maxX + half + Math.abs(way.x);
        boxes[at + 2] = box.minZ - half - Math.abs(way.z);
        boxes[at + 3] = box.maxZ + half + Math.abs(way.z);
        boxes[at + 4] = box.minY - half - Math.abs(way.y);
        boxes[at + 5] = box.maxY + half + Math.abs(way.y);
    }

    /** Whether the boxes of two players meet. */
    private boolean meet(final int one, final int other) {
        return meet(this.boxes, one, other);
    }

    /** The same for the boxes at two places. */
    public static boolean meet(final double[] boxes, final int one, final int other) {
        final int a = one * BOX;
        final int b = other * BOX;
        return boxes[a] <= boxes[b + 1] && boxes[a + 1] >= boxes[b] && boxes[a + 2] <= boxes[b + 3] && boxes[a + 3] >= boxes[b + 2]
            && boxes[a + 4] <= boxes[b + 5] && boxes[a + 5] >= boxes[b + 4];
    }

    /** Whether the bodies of two players can touch, wherever they go in their turns. */
    private boolean touch(final int one, final int other) {
        final double[] boxes = this.boxes;
        final int a = one * BOX;
        final int b = other * BOX;
        final double less = 2.0 * REACH;
        return boxes[a] <= boxes[b + 1] - less && boxes[a + 1] - less >= boxes[b] && boxes[a + 2] <= boxes[b + 3] - less && boxes[a + 3] - less >= boxes[b + 2]
            && boxes[a + 4] <= boxes[b + 5] - less && boxes[a + 5] - less >= boxes[b + 4];
    }

    /** Whether two players whose boxes meet, but whose bodies are apart, have to keep their order. While the plan is made: nobody moves. */
    private boolean share(final int one, final int other, final Member member) {
        if (!mayLeaveSomething(this.entities[one]) && !mayLeaveSomething(this.entities[other]) && !this.isHeld(one) && !this.isHeld(other)) {
            List<Entity> near = member.near;
            if (near == null) { // the same for all who are near him: whatever is in the boxes of two is in what they have in common
                near = member.near = member.touching.size < 0 ? this.entities[one].level().getEntities((Entity)null, this.boxOf(one)) : this.around(one);
            }
            final AABB box = this.boxOf(other);
            boolean something = false;
            for (int i = 0, size = near.size(); i < size && !something; ++i) {
                final Entity entity = near.get(i);
                something = entity != this.entities[one] && entity != this.entities[other] && entity.getBoundingBox().intersects(box) && this.isForBoth(entity, one, other);
            }
            final Member.Ints touching = member.touching;
            for (int i = 0; i < touching.size && !something; ++i) {
                final int third = touching.values[i];
                something = third != other && this.touch(other, third) && !this.entities[third].isSpectator();
            }
            if (Weft.VERIFY) {
                final boolean found = something;
                Verify.check("playersnear", found || !this.sharesAnything(one, other), () -> this.entities[one] + " and " + this.entities[other] + " both reach something");
            }
            if (!something) {
                return false;
            }
        }
        this.shares[one] = this.shares[other] = 1; // whoever writes it writes the same
        if (Weft.VERIFY) {
            this.sharing.add(pair(one, other));
        }
        return true;
    }

    /** What was in a tile and around it when the first one of it asked: everything that any player of the tile can reach. */
    private record Around(int x, int z, Entity[] entities) {
    }

    private static final VarHandle AROUND = MethodHandles.arrayElementVarHandle(Around[].class);
    private static final Entity[] NOTHING = {};

    /** Everything in the box of this player that counts for him and whoever else reaches it. Players only if there is something special about them: for the others see {@link Member#touching}. */
    private List<Entity> around(final int one) {
        final int x = Mth.floor(this.xs[one]) >> 3;
        final int z = Mth.floor(this.zs[one]) >> 3;
        final int tile = this.findTile(x, z);
        Around around = (Around)AROUND.getAcquire(this.arounds, tile);
        if (around == null || around.x != x || around.z != z) {
            around = new Around(x, z, this.lookAround(this.entities[one].level(), x << 3, z << 3));
            AROUND.setRelease(this.arounds, tile, around); // if two do that at the same time both have found the same
        }
        if (around.entities.length == 0) {
            return List.of();
        }
        final AABB box = this.boxOf(one);
        final List<Entity> near = new ArrayList<>(Math.min(around.entities.length, 16));
        for (final Entity entity : around.entities) {
            if (entity.getBoundingBox().intersects(box)) {
                near.add(entity);
            }
        }
        return near;
    }

    private Entity[] lookAround(final Level level, final int x, final int z) {
        final List<Entity> all = level.getEntities((Entity)null, new AABB(x - this.widest, HIGHEST * -1.0, z - this.widest, x + 8.0 + this.widest, HIGHEST, z + 8.0 + this.widest));
        int count = 0;
        final Entity[] left = new Entity[all.size()];
        for (int i = 0, size = left.length; i < size; ++i) {
            final Entity entity = all.get(i);
            if (!(entity instanceof Player) || this.placeOf(entity) < 0 || mayLeaveSomething(entity)) {
                left[count++] = entity;
            }
        }
        return count == 0 ? NOTHING : Arrays.copyOf(left, count);
    }

    /** Verify mode: the same, asked for these two alone. */
    private boolean sharesAnything(final int one, final int other) {
        final AABB first = this.boxOf(one);
        final AABB second = this.boxOf(other);
        for (final Entity entity : this.entities[one].level().getEntities((Entity)null, first.intersect(second))) {
            if (entity != this.entities[one] && entity != this.entities[other] && this.isForBoth(entity, one, other)) {
                return true;
            }
        }
        return false;
    }

    private AABB boxOf(final int place) {
        final double[] boxes = this.boxes;
        final int at = place * BOX;
        return new AABB(boxes[at], boxes[at + 4], boxes[at + 2], boxes[at + 1], boxes[at + 5], boxes[at + 3]);
    }

    /**
     * Whether both do something with an entity that both reach. A third player only if both can push him, for the sum of two pushes depends on their order in its last digits, or if there can be something
     * of his that both pick up.
     */
    private boolean isForBoth(final Entity entity, final int one, final int other) {
        if (!(entity instanceof Player) || mayLeaveSomething(entity)) {
            return true;
        }
        final int third = entity.weft$turnPlace;
        return third < 0 || third >= this.size || this.entities[third] != entity || this.touch(one, third) && this.touch(other, third);
    }

    /** Whether there can be something new beside him in the middle of the pass. */
    private static boolean mayLeaveSomething(final Entity entity) {
        return !(entity instanceof final Player player) || player.getHealth() <= FEW_HEARTS || !player.getShoulderEntityLeft().isEmpty() || !player.getShoulderEntityRight().isEmpty() || player.isPassenger();
    }

    /** Whether one of two players waits for the other. */
    private boolean keepOrder(final int one, final int other) {
        return this.meet(one, other) && (!this.air || this.touch(one, other) || this.shares[one] != 0 && this.shares[other] != 0);
    }

    @Override
    void use(final int piece, final Member member) {
        for (int i = piece << PIECE, end = Math.min(this.size, i + (1 << PIECE)); i < end; ++i) {
            final int first = member.uses;
            this.behindOthers(i, member);
            this.uses(i, piece, first, member.uses - first);
        }
    }

    /** Notes those before him whose boxes meet his. Whoever has to be done before one of those anyway needs no order of his own. */
    private void behindOthers(final int turn, final Member member) {
        final int at = turn * BOX;
        final int fromX = Mth.floor(this.boxes[at] - this.widest) >> 3;
        final int toX = Mth.floor(this.boxes[at + 1] + this.widest) >> 3;
        final int fromZ = Mth.floor(this.boxes[at + 2] - this.widest) >> 3;
        final int toZ = Mth.floor(this.boxes[at + 3] + this.widest) >> 3;
        member.near = null;
        int[] before = member.buffer;
        if (before.length < this.size) {
            before = member.buffer = new int[this.waits.length];
        }
        int count = 0;
        final Member.Ints touching = member.touching;
        touching.size = -1; // nobody has looked for them
        if ((toX - (long)fromX + 1L) * (toZ - (long)fromZ + 1L) > this.size) { // somebody is very fast
            for (int other = 0; other < turn; ++other) {
                if (this.meet(turn, other)) {
                    before[count++] = other;
                }
            }
        } else {
            final int last = this.few ? this.size : turn;
            touching.size = this.few ? 0 : -1;
            for (int z = fromZ; z <= toZ; ++z) {
                for (int x = fromX; x <= toX; ++x) {
                    final int tile = this.findTile(x, z);
                    for (int other = tile < 0 ? -1 : this.tiles[(tile << TILE) + HEAD] - 1; other >= 0; other = this.next[other]) {
                        if (other >= last || other == turn || !this.meet(turn, other)) {
                            continue;
                        }
                        if (other < turn) {
                            before[count++] = other;
                        }
                        if (this.few && this.touch(turn, other)) {
                            touching.add(other);
                        }
                    }
                }
            }
            Arrays.sort(before, 0, count);
        }
        int kept = 0; // at the end of the list, the last one first
        for (int i = count - 1; i >= 0; --i) {
            final int other = before[i];
            if (this.air && !this.touch(turn, other) && !this.share(turn, other, member)) {
                continue;
            }
            boolean known = false;
            for (int k = 0; k < kept && !known; ++k) {
                known = this.air ? this.touch(other, before[count - 1 - k]) : this.meet(other, before[count - 1 - k]);
            }
            if (!known) {
                before[count - 1 - kept++] = other;
                add(member, turn, other, WRITE);
            }
        }
        member.near = null;
    }

    @Override
    void link(final Member member, final int threads) {
        this.linkTurns(member);
        if (this.holds) {
            this.holdBack();
            this.shareLater(this.order, this.size, threads, this.part);
        } else {
            this.share(this.order, this.size, threads);
        }
        this.deep = DEEP.on();
        if (this.deep) {
            this.deepFirst(threads);
        }
    }

    private void holdBack() {
        for (int i = 0; i < this.size; ++i) {
            if (this.waitsForMain[i] != 0) {
                ++this.waits[i];
                this.held.add(i);
            }
        }
    }

    /** Each thread begins with those of its share behind whom the most turns stand one after the other. In the order of the map these can be the last ones, and then one thread works while the others wait. */
    private void deepFirst(final int threads) {
        for (int i = this.size - 1; i >= 0; --i) { // who waits is behind
            int most = 0;
            for (int node = this.followers[i]; node != -1; node = this.nextFollower(node)) {
                most = Math.max(most, this.depth[this.followerTurn(node)]);
            }
            this.depth[i] = most + this.costs[i];
        }
        final boolean loud = this.loud.count != 0;
        for (int thread = 0, from = 0; thread < threads; from = this.ends[thread++]) {
            for (int i = from + 1; i < this.ends[thread]; ++i) { // some dozens, and most of them have nobody behind them
                final int turn = this.run[i];
                final int key = this.key(turn, loud);
                int to = i;
                for (; to > from && this.key(this.run[to - 1], loud) < key; --to) {
                    this.run[to] = this.run[to - 1];
                }
                this.run[to] = turn;
            }
        }
    }

    /**
     * Takes the first turns of the longest rows out of the shares: a row that begins late ends late, however many threads are there, and the main thread, in whose share the first ones of the list are, can
     * come later than all others.
     */
    @Override
    Member.Ints first(final int threads) {
        final Member.Ints first = this.firsts;
        if (!this.isWeighed || !this.deep || threads < 2 || this.loud.count != 0) {
            return first;
        }
        int sum = 0;
        for (int i = 0; i < this.size; ++i) {
            sum += this.costs[i];
        }
        final int least = Math.max(LEAST_ROW, sum / (threads * 8));
        int left = 0;
        for (int thread = 0, i = 0; thread < threads; ++thread) {
            for (final int end = this.ends[thread]; i < end; ++i) {
                final int turn = this.run[i];
                if (this.depth[turn] < least) {
                    this.run[left++] = turn;
                    continue;
                }
                first.add(turn);
                int to = first.size - 1;
                for (; to > 0 && this.isBefore(turn, first.values[to - 1]); --to) { // a few
                    first.values[to] = first.values[to - 1];
                }
                first.values[to] = turn;
            }
            this.ends[thread] = left;
        }
        return first;
    }

    private int key(final int turn, final boolean loud) {
        return loud && this.loud.isFirst(turn) ? this.depth[turn] + this.size : this.depth[turn];
    }

    /** The first of two turns that wait for nobody any more. */
    @Override
    boolean isBefore(final int one, final int other) {
        return this.deep && this.depth[one] != this.depth[other] ? this.depth[one] > this.depth[other] : one < other;
    }

    @Override
    boolean isDeep() {
        return this.deep;
    }

    /** Whoever meets both writes the other one only while he holds it. */
    @Override
    boolean mayWrite(final int turn, final int other) {
        return this.keepOrder(turn, other);
    }

    /** Verify mode, whoever begins this turn: everybody before him whom he can meet is done, nobody behind him has begun, and nobody holds him back. By looking at all of them. */
    void checkOrder(final int turn, final boolean isBefore) {
        final int waits = (int)INTS.getAcquire(this.waits, turn);
        Verify.check("crowd.order", waits <= 0 && !(isBefore && this.isHeld(turn)), () -> this.entities[turn] + " begins and waits for " + waits + ", held " + this.isHeld(turn));
        for (int other = 0; other < this.size; ++other) {
            if (other == turn || !this.meet(turn, other) || this.air && !this.touch(turn, other) && !this.sharing.contains(pair(turn, other))) {
                continue; // two who both share something, but not with each other, have no order
            }
            final int state = (int)INTS.getAcquire(this.begun, other);
            final int its = other;
            Verify.check("crowd.order", other < turn ? state == OVER : state == 0, () -> this.entities[turn] + " at " + turn + " begins, " + this.entities[its] + " at " + its + " is at " + state);
        }
    }

    /** Verify mode: this turn is over, and those who wait for it do not know it yet. */
    void isOver(final int turn) {
        INTS.setRelease(this.begun, turn, OVER);
    }

    private static final int OVER = 2;
    /** Verify mode: those who are apart but reach the same thing. */
    private final java.util.Set<Long> sharing = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static long pair(final int one, final int other) {
        return (long)Math.min(one, other) << 32 | Math.max(one, other);
    }

    /** What lies around: another player who can pick it up as well meets this one. */
    @Override
    boolean mayWrite(final int turn, final Entity other) {
        final int at = turn * BOX;
        final double x = other.getX();
        final double y = other.getY();
        final double z = other.getZ();
        return x >= this.boxes[at] && x <= this.boxes[at + 1] && z >= this.boxes[at + 2] && z <= this.boxes[at + 3] && y >= this.boxes[at + 4] && y <= this.boxes[at + 5];
    }

    @Override
    boolean knows(final int turn, final int other) {
        return this.keepOrder(turn, other);
    }
}
