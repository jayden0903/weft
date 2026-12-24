package weft.skript.compile;

import java.util.Arrays;
import java.util.function.DoublePredicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import org.bukkit.Location;
import org.bukkit.craftbukkit.block.CraftBlock;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import weft.skript.Changes;
import weft.skript.Immutable;
import weft.skript.Name;

/**
 * One look at what a part of a script would do for a player, without doing any of it. It keeps account of all that the answer
 * depends on. The first effect that would change anything ends it, and so does everything that is not known here.
 *
 * <p>Values are those of Skript, and besides: {@link #HERE} for the place of the player, a {@link Moving} for a number that
 * comes from it, a {@link Far} for a place that a variable has, a {@link Gap} for its distance to one, and a {@link Spot} for a
 * block near it.</p>
 */
final class Sight {

    /** Ends a look. */
    static final class Stop extends RuntimeException {
        Stop() {
            super(null, null, false, false);
        }
    }

    static final Stop STOP = new Stop();

    static final Object HERE = new Object() {
        @Override
        public String toString() {
            return "here";
        }
    };

    /** Nothing but the distance to it can be asked: its text and what it is equal to also depend on where it looks. */
    record Far(Location place) {
    }

    record Gap(Location place) {
    }

    /** @param at which of the blocks of the look */
    record Spot(CraftBlock block, BlockState state, int at) {
    }

    private static final int MOST_STEPS = 4000;
    private static final int MOST_NAMES = 200;
    private static final int MOST_BLOCKS = 8;
    private static final int MOST_TESTS = 24;
    private static final int MOST_PLACES = 32;

    Still still;
    Hands hands;
    ServerPlayer player;
    Player subject;
    Event event;
    /** Local variables of the part, or of the function that is called right now. */
    Object[] locals;
    /** Which of those have been written, if it matters. */
    boolean[] written;
    /** The loops that the part, or that function, is in. */
    LoopRun[] runs;
    private int steps;
    int depth;
    /** {@link Still#epoch} at the beginning: another thread may load a script while this looks. */
    int epoch;

    final double[] low = new double[Moving.COUNT];
    final double[] high = new double[Moving.COUNT];
    private final double[] now = new double[Moving.COUNT];
    private int flagsAsked;

    private int counts;
    private final Changes[] changes = new Changes[31];
    private final int[] writes = new int[31];
    private final boolean[] whole = new boolean[31];
    private final long[] stripes = new long[31];
    private final int[] some = new int[31 * Changes.STRIPES];

    private static int looks;
    private int look;
    private int size;
    private final Name[] names = new Name[MOST_NAMES];
    private final Object[] values = new Object[MOST_NAMES];
    private final byte[] asked = new byte[MOST_NAMES];
    private final byte[] under = new byte[MOST_NAMES];

    private int nears;
    private final double[] nearAt = new double[MOST_BLOCKS * 3];
    private final BlockState[] states = new BlockState[MOST_BLOCKS];
    private int tests;
    private final BlockTest[] test = new BlockTest[MOST_TESTS];
    private final byte[] testOf = new byte[MOST_TESTS];
    private final boolean[] results = new boolean[MOST_TESTS];

    private long slots;
    private boolean asksSkript;

    private int places;
    private final Location[] place = new Location[MOST_PLACES];

    private static final Sight ONLY = new Sight();
    private boolean busy;

    /** One is enough, as there is only the main thread and a look runs nothing of a script. */
    static Sight of(final Still still, final ServerPlayer player, final Player subject, final Event event) {
        final Sight sight = ONLY.busy ? new Sight() : ONLY;
        sight.busy = true;
        sight.look = ++looks;
        sight.epoch = Still.epoch;
        sight.still = still;
        sight.hands = still == null ? null : still.hands;
        sight.player = player;
        sight.subject = subject;
        sight.event = event;
        for (int i = 0; i < Moving.COUNT; ++i) {
            sight.low[i] = Double.NEGATIVE_INFINITY;
            sight.high[i] = Double.POSITIVE_INFINITY;
        }
        sight.now[Moving.X] = player.getX();
        sight.now[Moving.Y] = player.getY();
        sight.now[Moving.Z] = player.getZ();
        sight.now[Moving.YAW] = Note.yaw(player);
        sight.now[Moving.PITCH] = player.getXRot();
        return sight;
    }

    /** Nothing of the player, the event or the script stays here. */
    void over() {
        this.still = null;
        this.hands = null;
        this.player = null;
        this.subject = null;
        this.event = null;
        this.locals = null;
        this.written = null;
        this.runs = null;
        this.steps = 0;
        this.depth = 0;
        this.flagsAsked = 0;
        Arrays.fill(this.changes, 0, this.counts, null);
        Arrays.fill(this.names, 0, this.size, null);
        Arrays.fill(this.values, 0, this.size, null);
        Arrays.fill(this.states, 0, this.nears, null);
        Arrays.fill(this.test, 0, this.tests, null);
        Arrays.fill(this.place, 0, this.places, null);
        this.counts = 0;
        this.size = 0;
        this.nears = 0;
        this.tests = 0;
        this.places = 0;
        this.slots = 0L;
        this.asksSkript = false;
        this.busy = false;
    }

    void step() {
        if (++this.steps > MOST_STEPS) {
            throw STOP;
        }
    }

    // --- numbers of the player

    /** Skript's own number, which then has to stay the very same. */
    Object exact(final Object value) {
        if (value instanceof final Moving moving) {
            this.pin(moving.probe);
            final double number = moving.at(this.now[moving.probe]);
            return moving.isFloat() ? (Object) (float) number : (Object) number;
        }
        if (value instanceof final Gap gap) {
            this.pin(Moving.X);
            this.pin(Moving.Y);
            this.pin(Moving.Z);
            return this.distance(gap);
        }
        if (value == HERE || value instanceof Spot || value != null && !this.isKnown(value)) {
            throw STOP;
        }
        return value;
    }

    /** Whether nobody can change it, so that it is the same as long as it is equal. The player is the subject of it all. */
    boolean isKnown(final Object value) {
        return Immutable.is(value.getClass()) || value == this.subject;
    }

    private void pin(final int probe) {
        final double now = this.now[probe];
        if (now == 0.0) {
            // 0 and -0 are the same place but not the same text
            throw STOP;
        }
        this.low[probe] = now;
        this.high[probe] = now;
    }

    void keep(final Moving moving, final double from, final double to, final DoublePredicate same) {
        final double at = this.now[moving.probe];
        if (!same.test(moving.at(at))) {
            throw STOP;
        }
        moving.keep(this.low, this.high, at, from, to, number -> same.test(moving.at(number)));
    }

    double at(final Moving moving) {
        return moving.at(this.now[moving.probe]);
    }

    double distance(final Gap gap) {
        return Note.distance(gap.place, this.now[Moving.X], this.now[Moving.Y], this.now[Moving.Z]);
    }

    /** The player may go this far in every direction. */
    void within(final double distance) {
        // the corner of a cube, and a little less for the rounding
        final double side = distance / 1.7320509 - 1.0e-6;
        for (int probe = Moving.X; probe <= Moving.Z; ++probe) {
            final double now = this.now[probe];
            this.low[probe] = Math.max(this.low[probe], side > 0.0 ? now - side : now);
            this.high[probe] = Math.min(this.high[probe], side > 0.0 ? now + side : now);
        }
    }

    /** value mod by, as long as it stays between the same two multiples. */
    Object modulo(final Moving value, final double by) {
        final double now = this.at(value);
        if (!(by > 0.0) || !Double.isFinite(by) || Math.abs(now) > 1.0e9) {
            return null;
        }
        final double times = Math.floor(now / by);
        final double margin = 1.0e-6 * by;
        final double from = times * by + margin;
        final double to = (times + 1.0) * by - margin;
        if (!(now > from && now < to)) {
            return null;
        }
        this.keep(value, from, to, number -> number >= from && number <= to);
        return value.then(Moving.Step.MODULO, by);
    }

    // --- flags and blocks

    int flags(final int asked) {
        this.flagsAsked |= asked;
        return Note.flags(this.player) & asked;
    }

    /** The block at a place that is so far from the player's. The player can go on to others like it. */
    Spot block(final double dx, final double dy, final double dz) {
        final BlockState state = Note.near(this.player, this.now[Moving.X] + dx, this.now[Moving.Y] + dy, this.now[Moving.Z] + dz);
        if (state == null || state.hasBlockEntity()) {
            throw STOP;
        }
        return new Spot(this.blockAt(dx, dy, dz), state, this.near(dx, dy, dz, state));
    }

    private CraftBlock blockAt(final double dx, final double dy, final double dz) {
        return CraftBlock.at(this.player.level(), BlockPos.containing(this.now[Moving.X] + dx, this.now[Moving.Y] + dy, this.now[Moving.Z] + dz));
    }

    boolean test(final Spot spot, final BlockTest test) {
        final boolean result = this.hands.compares(spot.block, test);
        this.result(spot.at, test, result);
        return result;
    }

    // --- variables

    private int below(final Changes found, final boolean list) {
        if (found == null) {
            throw STOP;
        }
        for (int i = 0; i < this.counts; ++i) {
            if (this.changes[i] == found) {
                this.whole[i] |= list;
                return i;
            }
        }
        if (this.counts == this.changes.length) {
            throw STOP;
        }
        this.changes[this.counts] = found;
        this.writes[this.counts] = found.writes();
        this.whole[this.counts] = list;
        this.stripes[this.counts] = 0L;
        return this.counts++;
    }

    /** The count of the changes near this variable, before its value is read. */
    private void stripe(final int below, final int stripe) {
        if ((this.stripes[below] & 1L << stripe) == 0L) {
            this.stripes[below] |= 1L << stripe;
            this.some[below * Changes.STRIPES + stripe] = this.changes[below].writes(stripe);
        }
    }

    /** Everything below the first part of this name matters. */
    void list(final Name name) {
        this.below(this.hands.changes(name), true);
    }

    /**
     * @param set only whether there is a value, which is given as true
     */
    Object read(final Name name, final boolean set) {
        final int below = this.below(this.hands.changes(name), false);
        if (!name.single) {
            throw STOP;
        }
        this.stripe(below, name.stripe);
        final Object value = this.hands.read(name);
        final Object kept;
        if (set) {
            kept = value != null;
        } else if (value instanceof final Location place && place.getClass() == Location.class) {
            // a value that others can change where it is
            if (!place.isWorldLoaded() || place.getWorld() != this.player.level().getWorld()) {
                throw STOP;
            }
            this.place(place);
            this.note(name, true, Note.SET, below);
            // a new one in its place is another object
            this.whole[below] = true;
            return new Far(place);
        } else if (value != null && !Immutable.is(value.getClass())) {
            throw STOP;
        } else {
            kept = value;
        }
        this.note(name, kept, set ? Note.SET : Note.SAME, below);
        return set ? value != null ? Boolean.TRUE : null : value;
    }

    private void note(final Name name, final Object value, final byte asked, final int below) {
        if (name.look == this.look) {
            final int at = name.lookAt;
            if (this.asked[at] == Note.SET && asked == Note.SAME) {
                this.asked[at] = asked;
                this.values[at] = value;
            }
            return;
        }
        if (this.size == MOST_NAMES) {
            throw STOP;
        }
        name.look = this.look;
        name.lookAt = this.size;
        this.names[this.size] = name;
        this.values[this.size] = value;
        this.asked[this.size] = asked;
        this.under[this.size++] = (byte) below;
    }

    // --- items

    void items(final long slots) {
        this.slots |= slots;
    }

    /** A condition that only depends on these items and on constants, decided by Skript itself. */
    boolean holds(final Object condition, final long slots) {
        this.items(slots);
        this.asksSkript = true;
        return this.hands.check(condition, this.event);
    }

    // --- the end

    void write(final Note note, final int answer) {
        note.epoch = this.epoch;
        note.answer = answer;
        note.over = false;
        note.hands = this.hands;
        note.lowX = this.low[Moving.X];
        note.highX = this.high[Moving.X];
        note.lowY = this.low[Moving.Y];
        note.highY = this.high[Moving.Y];
        note.lowZ = this.low[Moving.Z];
        note.highZ = this.high[Moving.Z];
        note.lowYaw = this.low[Moving.YAW];
        note.highYaw = this.high[Moving.YAW];
        note.lowPitch = this.low[Moving.PITCH];
        note.highPitch = this.high[Moving.PITCH];
        note.turns = note.lowYaw != Double.NEGATIVE_INFINITY || note.highYaw != Double.POSITIVE_INFINITY || note.lowPitch != Double.NEGATIVE_INFINITY || note.highPitch != Double.POSITIVE_INFINITY;
        note.flagsAsked = this.flagsAsked;
        note.flags = Note.flags(this.player) & this.flagsAsked;
        note.changes = this.counts == 0 ? Note.NONE : Arrays.copyOf(this.changes, this.counts);
        note.writes = this.counts == 0 ? null : Arrays.copyOf(this.writes, this.counts);
        note.whole = this.counts == 0 ? null : Arrays.copyOf(this.whole, this.counts);
        this.names(note);
        note.states = this.nears == 0 ? Note.NO_BLOCKS : Arrays.copyOf(this.states, this.nears);
        note.nearAt = this.nears == 0 ? null : Arrays.copyOf(this.nearAt, this.nears * 3);
        note.tests = this.nears == 0 ? null : Arrays.copyOf(this.test, this.tests);
        note.testOf = this.nears == 0 ? null : Arrays.copyOf(this.testOf, this.tests);
        note.results = this.nears == 0 ? null : Arrays.copyOf(this.results, this.tests);
        note.items = this.slots == 0L ? null : new Carried(this.player, this.slots);
        note.settings = this.asksSkript ? this.hands.settings() : -1;
        note.places = this.places == 0 ? Note.NO_PLACES : Arrays.copyOf(this.place, this.places);
        note.placeAt = this.places == 0 ? null : new double[this.places * 3];
        for (int i = 0; i < this.places; ++i) {
            note.placeAt[i * 3] = this.place[i].getX();
            note.placeAt[i * 3 + 1] = this.place[i].getY();
            note.placeAt[i * 3 + 2] = this.place[i].getZ();
        }
    }

    /** The names in the order of the counts that they belong to. */
    private void names(final Note note) {
        int bits = 0;
        for (int i = 0; i < this.counts; ++i) {
            bits += Long.bitCount(this.stripes[i]);
        }
        note.stripes = this.counts == 0 ? null : Arrays.copyOf(this.stripes, this.counts);
        note.some = bits == 0 ? null : new int[bits];
        note.upTo = bits == 0 ? null : new short[bits];
        note.names = this.size == 0 ? Note.NO_NAMES : new Name[this.size];
        note.values = this.size == 0 ? null : new Object[this.size];
        note.asked = this.size == 0 ? null : new byte[this.size];
        int stripe = 0;
        int to = 0;
        for (int i = 0; i < this.counts; ++i) {
            for (long left = this.stripes[i]; left != 0L; left &= left - 1L) {
                final int at = Long.numberOfTrailingZeros(left);
                for (int j = 0; j < this.size; ++j) {
                    if (this.under[j] == i && this.names[j].stripe == at) {
                        note.names[to] = this.names[j];
                        note.values[to] = this.values[j];
                        note.asked[to++] = this.asked[j];
                    }
                }
                note.some[stripe] = this.some[i * Changes.STRIPES + at];
                note.upTo[stripe++] = (short) to;
            }
        }
    }

    /** All that another note depends on, which was asked just now. */
    void add(final Note note) {
        this.low[Moving.X] = Math.max(this.low[Moving.X], note.lowX);
        this.high[Moving.X] = Math.min(this.high[Moving.X], note.highX);
        this.low[Moving.Y] = Math.max(this.low[Moving.Y], note.lowY);
        this.high[Moving.Y] = Math.min(this.high[Moving.Y], note.highY);
        this.low[Moving.Z] = Math.max(this.low[Moving.Z], note.lowZ);
        this.high[Moving.Z] = Math.min(this.high[Moving.Z], note.highZ);
        this.low[Moving.YAW] = Math.max(this.low[Moving.YAW], note.lowYaw);
        this.high[Moving.YAW] = Math.min(this.high[Moving.YAW], note.highYaw);
        this.low[Moving.PITCH] = Math.max(this.low[Moving.PITCH], note.lowPitch);
        this.high[Moving.PITCH] = Math.min(this.high[Moving.PITCH], note.highPitch);
        this.flagsAsked |= note.flagsAsked;
        this.hands = note.hands;
        int stripe = 0;
        int from = 0;
        for (int i = 0; i < note.changes.length; ++i) {
            final Changes changes = note.changes[i];
            final int below = this.below(changes, note.whole[i]);
            if (note.writes[i] != this.writes[below]) {
                throw STOP;
            }
            for (long left = note.stripes[i]; left != 0L; left &= left - 1L) {
                final int at = Long.numberOfTrailingZeros(left);
                this.stripe(below, at);
                if (note.some[stripe] != this.some[below * Changes.STRIPES + at]) {
                    throw STOP;
                }
                for (final int to = note.upTo[stripe++]; from < to; ++from) {
                    this.note(note.names[from], note.values[from], note.asked[from], below);
                }
            }
        }
        for (int i = 0; i < note.states.length; ++i) {
            final int near = this.near(note.nearAt[i * 3], note.nearAt[i * 3 + 1], note.nearAt[i * 3 + 2], note.states[i]);
            for (int j = 0; j < note.tests.length; ++j) {
                if (note.testOf[j] == i) {
                    this.result(near, note.tests[j], note.results[j]);
                }
            }
        }
        for (final Location place : note.places) {
            this.place(place);
        }
        if (note.items != null) {
            this.items(note.items.slots);
        }
        this.asksSkript |= note.settings >= 0;
    }

    private void place(final Location place) {
        if (this.places == MOST_PLACES) {
            throw STOP;
        }
        this.place[this.places++] = place;
    }

    /** Which of the blocks it is that is so far from the player. */
    private int near(final double dx, final double dy, final double dz, final BlockState state) {
        for (int i = 0; i < this.nears; ++i) {
            if (this.nearAt[i * 3] == dx && this.nearAt[i * 3 + 1] == dy && this.nearAt[i * 3 + 2] == dz) {
                if (this.states[i] != state) {
                    throw STOP;
                }
                return i;
            }
        }
        if (this.nears == MOST_BLOCKS) {
            throw STOP;
        }
        this.nearAt[this.nears * 3] = dx;
        this.nearAt[this.nears * 3 + 1] = dy;
        this.nearAt[this.nears * 3 + 2] = dz;
        this.states[this.nears] = state;
        return this.nears++;
    }

    private void result(final int near, final BlockTest test, final boolean result) {
        if (this.tests == MOST_TESTS) {
            throw STOP;
        }
        this.test[this.tests] = test;
        this.testOf[this.tests] = (byte) near;
        this.results[this.tests++] = result;
    }
}
