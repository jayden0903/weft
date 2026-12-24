package weft.team;

import java.util.Arrays;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * The {@link Plan} of the second halves of players' turns: two of them keep their order if they can pick up the same thing.
 *
 * <p>There are no queues. Each player has a box that is a little larger than what he can touch, and he waits for those before him whose boxes meet his.</p>
 */
public final class PlayerPlan extends Plan {

    /** A player picks up what is within one block. So far apart two of them have nothing in common. */
    private static final double APART = 2.25;
    /** Numbers of a box. */
    public static final int BOX = 6;
    /** Places of a piece of the second step, as a power of two. Players are few, and each of them is looked at for long. */
    private static final int PIECE = 3;

    private Round round;
    private byte[] states = {};
    private int[] order = {};
    /** A little more than the box in which the turn can touch something. */
    private double[] boxes = {};
    /** How far the box of any of them reaches from his middle. */
    private double widest;

    void prepare(final Round round, final int size, final int threads, final double part) {
        this.prepare(size, threads, PIECE, part);
        this.round = round;
        if (this.entities.length < size) {
            final int capacity = this.waits.length;
            this.entities = new Entity[capacity];
            this.kinds = new Kind[capacity];
            this.states = new byte[capacity];
            this.order = new int[capacity];
            this.boxes = new double[capacity * BOX];
            for (int i = 0; i < capacity; ++i) {
                this.order[i] = i;
            }
        }
    }

    @Override
    void release() {
        Arrays.fill(this.entities, 0, Math.min(this.size, this.entities.length), null);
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
    void enter(final Member member) {
        this.clear(this.size);
        this.widest = 0.0;
        for (int i = 0; i < this.size; ++i) {
            final Entity entity = this.round.at(i);
            this.entities[i] = entity;
            this.resource[i] = i;
            entity.weft$turnPlace = i;
            final Kind kind = this.kinds[i] = Kind.of(entity);
            this.states[i] = (byte)kind.stateOf(entity);
            if (kind.fence || kind.ofPlugin) {
                this.loud.how[i] = LoudTurns.FENCE;
                this.fence(i);
            } else if (this.loud.on && this.round.isLoud(i)) {
                this.loud.how[i] = LoudTurns.BESIDE;
            }
            this.enterBox(i, entity);
            final int tile = this.makeTile(Mth.floor(entity.getX()) >> 3, Mth.floor(entity.getZ()) >> 3, member) << TILE;
            this.next[i] = this.tiles[tile + HEAD] - 1;
            this.tiles[tile + HEAD] = i + 1;
        }
    }

    /** Entered: a little more than the box in which the turn can touch something. If two of these meet, the players keep their order. */
    private void enterBox(final int place, final Entity entity) {
        final double[] boxes = this.boxes;
        box(boxes, place, entity);
        final int at = place * BOX;
        final double x = entity.getX();
        final double z = entity.getZ();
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
        int[] before = member.buffer;
        if (before.length < this.size) {
            before = member.buffer = new int[this.waits.length];
        }
        int count = 0;
        if ((toX - (long)fromX + 1L) * (toZ - (long)fromZ + 1L) > this.size) { // somebody is very fast
            for (int other = 0; other < turn; ++other) {
                if (this.meet(turn, other)) {
                    before[count++] = other;
                }
            }
        } else {
            for (int z = fromZ; z <= toZ; ++z) {
                for (int x = fromX; x <= toX; ++x) {
                    final int tile = this.findTile(x, z);
                    for (int other = tile < 0 ? -1 : this.tiles[(tile << TILE) + HEAD] - 1; other >= 0; other = this.next[other]) {
                        if (other < turn && this.meet(turn, other)) {
                            before[count++] = other;
                        }
                    }
                }
            }
            Arrays.sort(before, 0, count);
        }
        int kept = 0; // at the end of the list, the last one first
        for (int i = count - 1; i >= 0; --i) {
            final int other = before[i];
            boolean known = false;
            for (int k = 0; k < kept && !known; ++k) {
                known = this.meet(other, before[count - 1 - k]);
            }
            if (!known) {
                before[count - 1 - kept++] = other;
                add(member, turn, other, WRITE);
            }
        }
    }

    @Override
    void link(final Member member, final int threads) {
        this.linkTurns(member);
        this.share(this.order, this.size, threads);
    }

    /** Whoever meets both writes the other one only while he holds it. */
    @Override
    boolean mayWrite(final int turn, final int other) {
        return this.meet(turn, other);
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
        return this.meet(turn, other);
    }
}
