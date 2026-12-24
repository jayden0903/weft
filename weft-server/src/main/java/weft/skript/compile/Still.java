package weft.skript.compile;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.player.PlayerEvent;
import weft.Verify;
import weft.Weft;
import weft.skript.Changes;
import weft.skript.SkriptPatches;

/**
 * Knows when a trigger, or the body of a loop over players, would do nothing for a player, without running it.
 *
 * <p>Most triggers that run for every move only find out that nothing has changed: the player is in the same region, in the
 * same chunk, and the variable says so already. {@link Sight} looks once at what the lines would do, and writes a
 * {@link Note} of all that this depended on: between which coordinates every comparison comes out the same, which variables
 * were read, which block was looked at. As long as that is so there is nothing to run.</p>
 *
 * <p>The player holds the notes, the trigger holds this. With -Dweft.verify=true the lines run nevertheless, and every effect
 * of theirs is one too many.</p>
 */
public final class Still {

    /** Goes up when a function or a trigger comes or goes: what a script does may be another thing then. */
    static volatile int epoch;

    /** Only with -Dweft.skript.code.log=true, for the log. */
    private static final List<WeakReference<Object>> ALL = new ArrayList<>();

    private final Seat seat = Seat.take();
    final Hands hands;
    final Lines lines;
    private final String name;
    private final boolean body;
    /** What {@link Hands#settings} has in its last bit while the names in the lines are right. */
    private final int insensitive;

    /** How often a look came to an end, and how often to nothing. */
    private int looks;
    private int nothing;
    // for the log
    private int asked;
    private int held;
    private final java.util.Map<String, Integer> stops = new java.util.TreeMap<>();
    private int since;
    private int rest = 256;

    Still(final Hands hands, final Lines lines, final String name, final boolean body, final boolean insensitive) {
        this.hands = hands;
        this.lines = lines;
        this.name = name;
        this.body = body;
        this.insensitive = insensitive ? 1 : 0;
        if (Compiler.TELL) {
            tell(this);
        }
    }

    /** It is asked for its numbers at the end. */
    static void tell(final Object one) {
        synchronized (ALL) {
            ALL.add(new WeakReference<>(one));
        }
    }

    private static final java.util.Map<Object, WeakReference<Still>> BY_TRIGGER = new java.util.WeakHashMap<>();
    private static volatile int made;

    /** Goes up when there is one more for a trigger. */
    public static int made() {
        return made;
    }

    @SuppressWarnings("NonAtomicOperationOnVolatileField")
    static void add(final Object trigger, final Still still) {
        synchronized (BY_TRIGGER) {
            BY_TRIGGER.put(trigger, new WeakReference<>(still));
            ++made;
        }
    }

    /** Those of these triggers, null where there is none, or null if there are none at all. */
    public static Together of(final List<?> triggers) {
        Still[] found = null;
        synchronized (BY_TRIGGER) {
            for (int i = 0; i < triggers.size(); ++i) {
                final WeakReference<Still> one = BY_TRIGGER.get(triggers.get(i));
                final Still still = one == null ? null : one.get();
                if (still != null) {
                    found = found == null ? new Still[triggers.size()] : found;
                    found[i] = still;
                }
            }
        }
        return found == null ? null : Together.of(found);
    }

    /** Null if the first line is one that always does something. */
    static Still of(final Hands hands, final Lines lines, final String name, final boolean body, final boolean insensitive) {
        Lines.Line line = lines.first;
        while (line != null && line.kind == Lines.Kind.GO) {
            line = line.then;
        }
        return line == null || line.kind == Lines.Kind.STOP ? null : new Still(hands, lines, name, body, insensitive);
    }

    /** Scripts may be loaded on several threads. */
    @SuppressWarnings("NonAtomicOperationOnVolatileField")
    public static synchronized void forget() {
        ++epoch;
    }

    /** Only the server thread. */
    private static int settings = -1;

    /** Skript's settings now. They can be loaded again at any time, and what was found out with other ones is wrong then. */
    static int settings(final Hands hands) {
        final int now = hands.settings();
        if (now != settings) {
            settings = now;
            forget();
        }
        return now;
    }

    /** Whether the trigger would do nothing for the player of this event. */
    public boolean nothing(final Event event) {
        return event instanceof final PlayerEvent of && this.nothing(of.getPlayer(), event);
    }

    /** Whether the body would do nothing for this player. */
    public boolean nothing(final Object value, final Event event) {
        if (Weft.VERIFY) {
            expected = null;
        }
        if (!SkriptPatches.STILL.on() || Changes.waiting || this.lines.calls && this.hands.functionEvents() || !(value instanceof final CraftPlayer player)) {
            return false;
        }
        final ServerPlayer handle = player.getHandle();
        if (value.getClass() != CraftPlayer.class || handle.valid == false && this.body) {
            return false;
        }
        if ((settings(this.hands) & 1) != this.insensitive) {
            // the trigger itself sees that its code is out of date
            return false;
        }
        ++this.asked;
        Note note = this.seat.note(handle.weft$notes);
        if (note != null) {
            final int answer = ALWAYS ? Note.OLD : note.ask(handle);
            if (answer != Note.OLD) {
                ++note.lasted;
                if (answer == Note.NOTHING) {
                    ++this.held;
                }
                return answer == Note.NOTHING && this.isNothing();
            }
            if (note.waiting > 0 && !ALWAYS) {
                --note.waiting;
                return false;
            }
            if (note.lasted < 4) {
                // looking takes longer than running
                note.pause = Math.min(64, note.pause * 2 + 1);
                note.waiting = note.pause;
            } else {
                note.pause = 0;
            }
        } else {
            note = new Note(this.seat.serial);
        }
        if (this.nothing == 0 && this.looks >= 64) {
            // may be one that does something every time
            if (++this.since < this.rest) {
                return false;
            }
            this.since = 0;
            this.rest = Math.min(1 << 20, this.rest * 2);
        }
        Note.room(handle, this.seat.place)[this.seat.place] = note;
        return this.look(note, handle, player, event) == Note.NOTHING && this.isNothing();
    }

    /** Never trusts a note, to measure what a look costs. */
    private static final boolean ALWAYS = Boolean.getBoolean("weft.skript.still.always");

    /** The one that was asked last. */
    Note note(final ServerPlayer player) {
        return this.seat.note(player.weft$notes);
    }

    private int look(final Note note, final ServerPlayer handle, final Player player, final Event event) {
        final Sight sight = Sight.of(this, handle, player, event);
        int answer = Note.SOMETHING;
        try {
            sight.locals = new Object[this.lines.locals];
            sight.written = this.body ? new boolean[this.lines.locals] : null;
            try {
                this.lines.run(sight);
                answer = Note.NOTHING;
                ++this.nothing;
            } catch (final Sight.Stop stop) {
                // that it comes to this effect depends on what was looked at until here
                if (Compiler.TELL) {
                    this.stops.merge(this.lines.stoppedAt(), 1, Integer::sum);
                }
            } catch (final RuntimeException e) {
                if (Weft.VERIFY) {
                    Verify.check("skript.still", false, () -> this.name + ": " + e + " at " + e.getStackTrace()[0]);
                }
            }
            ++this.looks;
            note.lasted = 0;
            sight.write(note, answer);
        } catch (final StackOverflowError e) {
            // the script calls itself without end. The trigger comes to the same, and Skript says which one it was
            note.over = true;
            answer = Note.SOMETHING;
        } finally {
            sight.over();
        }
        return answer;
    }

    // --- with -Dweft.verify=true

    /** The one that has said that nothing comes until the next question. */
    private static Still expected;

    boolean isNothing() {
        if (!Weft.VERIFY) {
            return true;
        }
        expected = this;
        Verify.check("skript.still", true, () -> this.name);
        return false;
    }

    /** The code of a trigger comes to a line that does something. */
    public static void happens(final Object line) {
        final Still still = expected;
        if (still != null) {
            expected = null;
            Verify.check("skript.still", false, () -> still.name + " was to do nothing, but comes to " + line);
        }
    }

    public static boolean isAsked() {
        return expected != null;
    }

    /** What was expected is over. */
    public static void over() {
        expected = null;
    }

    @Override
    public String toString() {
        return this.name + ": asked " + this.asked + ", " + this.held + " times it was still so, " + this.looks + " looks, " + this.nothing + " came to nothing" + (this.stops.isEmpty() ? "" : ", stopped at " + this.stops);
    }

    static String report() {
        final StringBuilder out = new StringBuilder();
        synchronized (ALL) {
            for (final WeakReference<Object> place : ALL) {
                final Object still = place.get();
                if (still != null) {
                    out.append("\n  ").append(still);
                }
            }
        }
        return out.toString();
    }
}
