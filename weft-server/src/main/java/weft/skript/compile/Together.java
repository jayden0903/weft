package weft.skript.compile;

import net.minecraft.server.level.ServerPlayer;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.event.Event;
import org.bukkit.event.player.PlayerEvent;
import weft.Weft;
import weft.skript.Changes;

/**
 * All triggers of one event of a player. Those that have nothing to do most of the time are asked with one {@link Note} for all
 * of them, which is put together out of their own. It is made again when one of them had something to look at.
 */
public final class Together {

    private final Still[] of;
    private final Hands hands;
    private final Seat seat = Seat.take();
    /** Of the triggers that call functions of scripts, or null. */
    private final Still calls;
    /** Times that the notes could not be put together, one after the other. */
    private int failed;

    private Together(final Still[] of) {
        this.of = of;
        Still calls = null;
        Hands hands = null;
        for (final Still still : of) {
            hands = still != null ? still.hands : hands;
            calls = still != null && still.lines.calls ? still : calls;
        }
        this.calls = calls;
        this.hands = hands;
    }

    /** @param of by the place of their triggers, null where there is none */
    static Together of(final Still[] of) {
        return new Together(of);
    }

    public Still still(final int trigger) {
        return this.of[trigger];
    }

    private static ServerPlayer player(final Event event) {
        return event instanceof final PlayerEvent playerEvent && playerEvent.getPlayer() instanceof final CraftPlayer player && player.getClass() == CraftPlayer.class ? player.getHandle() : null;
    }

    /** The triggers, one bit for each, that would do nothing now. Those without a bit have to be asked. */
    public long nothing(final Event event) {
        final ServerPlayer player = player(event);
        final Note note = player == null ? null : this.seat.note(player.weft$notes);
        Still.settings(this.hands);
        return note != null && !Changes.waiting && note.ask(player) == Note.NOTHING && (this.calls == null || !this.calls.hands.functionEvents()) ? note.triggers : 0L;
    }

    /** @param nothing the triggers that were asked just now and would do nothing */
    public void join(final Event event, final long nothing) {
        if (Long.bitCount(nothing) < 2 || this.failed >= 64 && (++this.failed & 63) != 0) {
            return;
        }
        final ServerPlayer player = player(event);
        if (player == null) {
            return;
        }
        final Sight sight = Sight.of(null, player, null, event);
        try {
            for (long left = nothing; left != 0L; left &= left - 1L) {
                final Note note = this.of[Long.numberOfTrailingZeros(left)].note(player);
                if (note == null || note.answer != Note.NOTHING || note.epoch != sight.epoch || note.ask(player) != Note.NOTHING) { // the last: a trigger that came after it may have done something
                    return;
                }
                sight.add(note);
            }
            final Note[] notes = Note.room(player, this.seat.place);
            Note note = this.seat.note(notes);
            if (note == null) {
                notes[this.seat.place] = note = new Note(this.seat.serial);
            }
            note.triggers = nothing;
            sight.write(note, Note.NOTHING);
            this.failed = 0;
        } catch (final Sight.Stop stop) {
            // too much for one, or something changed in between
            ++this.failed;
        } finally {
            sight.over();
        }
    }

    /** Whether the trigger can be left out. With -Dweft.verify=true it runs nevertheless and must not do anything. */
    public boolean leaves(final int trigger) {
        return !Weft.VERIFY || this.of[trigger].isNothing();
    }}
