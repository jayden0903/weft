package weft.skript.compile;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import org.bukkit.Location;
import org.bukkit.util.NumberConversions;
import weft.skript.Changes;
import weft.skript.Name;

/**
 * What a part of a script came to for one player, and all that it had looked at. The player holds it. It holds nothing of
 * Skript and no entity, and goes when the player comes into another world.
 */
public final class Note {

    static final int NOTHING = 0;
    static final int SOMETHING = 1;
    static final int OLD = 2;

    /** What is asked of a variable. */
    static final byte SAME = 0;
    static final byte SET = 1;

    /** Whose note this is, see {@link Still#serial}. */
    final int serial;
    /** {@link Still#epoch} then. */
    int epoch;
    /** One of the variables has another value. */
    boolean over;
    Hands hands;
    /** For {@link Sidebar}. */
    Object shown;
    /** {@link #NOTHING}: with these the part has no effect. {@link #SOMETHING}: it has one, or it is not known. */
    int answer = SOMETHING;
    /** For {@link Together}: whose notes this was put together of. */
    long triggers;

    // the stretch of every number, see Moving
    double lowX, highX, lowY, highY, lowZ, highZ;
    boolean turns;
    double lowYaw, highYaw, lowPitch, highPitch;

    int flags;
    int flagsAsked;

    /** All changes below these first parts are counted there, and that was the count. */
    Changes[] changes = NONE;
    int[] writes;
    /** Whether a whole list was read, so that every change counts. */
    boolean[] whole;
    /** Which stripes of them the names are in, a bit for each. */
    long[] stripes;
    /** For every one of those bits, one after the other: its count, and up to where its names go. */
    int[] some;
    short[] upTo;
    Name[] names = NO_NAMES;
    /** Nothing but values that never change, and true or false for {@link #SET}. */
    Object[] values;
    byte[] asked;

    /** Blocks that are always so far from the player, and what was found out about them. */
    BlockState[] states = NO_BLOCKS;
    double[] nearAt;
    BlockTest[] tests;
    /** Which of the blocks a test belongs to. */
    byte[] testOf;
    boolean[] results;

    /** The items that were looked at, null for none. */
    Carried items;
    /** Skript's own settings then, for conditions that were left to it; below zero if there were none. */
    int settings = -1;

    /** Places that a variable has. Anybody can change them where they are. */
    Location[] places = NO_PLACES;
    double[] placeAt;

    // --- how long it lasts
    /** Times it was asked since it was made. */
    int lasted;
    /** Times to wait before the next one is made. */
    int pause;
    int waiting;

    static final Changes[] NONE = {};
    static final Name[] NO_NAMES = {};
    static final BlockState[] NO_BLOCKS = {};
    static final Location[] NO_PLACES = {};

    Note(final int serial) {
        this.serial = serial;
    }

    static final int GROUND = 1;
    static final int SNEAKS = 2;
    static final int SPRINTS = 4;

    static int flags(final ServerPlayer player) {
        return (player.onGround ? GROUND : 0) | (player.isShiftKeyDown() ? SNEAKS : 0) | (player.isSprinting() ? SPRINTS : 0);
    }

    static double yaw(final ServerPlayer player) {
        // what Skript's yaw of a player is
        final float yaw = Location.normalizeYaw(player.getBukkitYaw());
        return yaw < 0 ? yaw + 360 : yaw;
    }

    /** {@link #answer} if all is as it was, else {@link #OLD}. */
    int ask(final ServerPlayer player) {
        final double x = player.getX();
        final double z = player.getZ();
        final double y = player.getY();
        if (!(x >= this.lowX && x <= this.highX && z >= this.lowZ && z <= this.highZ && y >= this.lowY && y <= this.highY) || this.epoch != Still.epoch || this.over) {
            return OLD;
        }
        if (this.flagsAsked != 0 && (flags(player) & this.flagsAsked) != this.flags) {
            return OLD;
        }
        if (this.turns) {
            final double yaw = yaw(player);
            final double pitch = player.getXRot();
            if (!(yaw >= this.lowYaw && yaw <= this.highYaw && pitch >= this.lowPitch && pitch <= this.highPitch)) {
                return OLD;
            }
        }
        for (int i = 0; i < this.changes.length; ++i) {
            if (this.changes[i].writes() != this.writes[i]) {
                if (!this.unchanged()) {
                    // the counts are new ones already
                    this.over = true;
                    return OLD;
                }
                break;
            }
        }
        for (int i = 0; i < this.states.length; ++i) {
            final BlockState state = near(player, x + this.nearAt[i * 3], y + this.nearAt[i * 3 + 1], z + this.nearAt[i * 3 + 2]);
            if (state != this.states[i] && !this.passes(i, state)) {
                return OLD;
            }
        }
        for (int i = 0; i < this.places.length; ++i) {
            if (!samePlace(this.places[i], player, this.placeAt, i * 3)) {
                return OLD;
            }
        }
        if (this.items != null && !this.items.isSame(player) || this.settings >= 0 && this.settings != this.hands.settings()) {
            return OLD;
        }
        return this.answer;
    }

    /** The block at a place near the player, null if nothing is loaded there. */
    static BlockState near(final ServerPlayer player, final double x, final double y, final double z) {
        final BlockPos pos = BlockPos.containing(x, y, z);
        weft.lane.Api.at(player.level(), pos); // a team may be at work beside this listener
        return player.level().hasChunkAt(pos) ? player.weft$blockState(pos) : null;
    }

    /** Whether another block gives the same answers. */
    private boolean passes(final int near, final BlockState state) {
        if (state == null || state.hasBlockEntity()) {
            return false;
        }
        for (int i = 0; i < this.tests.length; ++i) {
            if (this.testOf[i] == near && this.tests[i].known(state) != (this.results[i] ? 1 : 0)) {
                return false;
            }
        }
        this.states[near] = state;
        return true;
    }

    static boolean samePlace(final Location place, final ServerPlayer player, final double[] at, final int from) {
        return place.getX() == at[from] && place.getY() == at[from + 1] && place.getZ() == at[from + 2] && place.isWorldLoaded() && place.getWorld() == player.level().getWorld();
    }

    /** Something was written below the same first parts. Looks whether it was one of these variables. */
    private boolean unchanged() {
        int stripe = 0;
        for (int i = 0; i < this.changes.length; ++i) {
            final Changes changes = this.changes[i];
            final int now = changes.writes();
            if (now == this.writes[i]) {
                stripe += Long.bitCount(this.stripes[i]);
                continue;
            }
            if (this.whole[i] || changes.over) {
                return false;
            }
            // both before the values are read: what is written from here on is asked for the next time
            this.writes[i] = now;
            for (long left = this.stripes[i]; left != 0L; left &= left - 1L, ++stripe) {
                final int count = changes.writes(Long.numberOfTrailingZeros(left));
                if (count != this.some[stripe]) {
                    this.some[stripe] = count;
                    if (!this.same(stripe == 0 ? 0 : this.upTo[stripe - 1], this.upTo[stripe])) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private boolean same(final int from, final int to) {
        for (int i = from; i < to; ++i) {
            final Object value = this.hands.read(this.names[i]);
            if (this.asked[i] == SET ? (value != null) != (Boolean) this.values[i] : !java.util.Objects.equals(value, this.values[i]) || !this.hands.inTree(this.names[i], value)) {
                return false;
            }
        }
        return true;
    }

    /** The notes of the player, with room for this place. */
    static Note[] room(final ServerPlayer player, final int place) {
        Note[] notes = player.weft$notes;
        if (notes == null || place >= notes.length) {
            notes = notes == null ? new Note[Math.max(8, place + 1)] : java.util.Arrays.copyOf(notes, place + 8);
            player.weft$notes = notes;
        }
        return notes;
    }

    static double distance(final Location place, final double x, final double y, final double z) {
        return Math.sqrt(NumberConversions.square(x - place.getX()) + NumberConversions.square(y - place.getY()) + NumberConversions.square(z - place.getZ()));
    }
}
