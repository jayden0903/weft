package weft.skript.compile;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/** Where the players have their notes for something. The place is given to something else when this is gone. */
final class Seat {

    private static final List<WeakReference<Seat>> TAKEN = new ArrayList<>();
    private static int serials;

    final int place;
    /** What the notes are marked with. */
    final int serial;

    private Seat(final int place, final int serial) {
        this.place = place;
        this.serial = serial;
    }

    static synchronized Seat take() {
        int free = 0;
        while (free < TAKEN.size() && !TAKEN.get(free).refersTo(null)) {
            ++free;
        }
        final Seat seat = new Seat(free, ++serials);
        final WeakReference<Seat> self = new WeakReference<>(seat);
        if (free == TAKEN.size()) {
            TAKEN.add(self);
        } else {
            TAKEN.set(free, self);
        }
        return seat;
    }

    Note note(final Note[] notes) {
        final Note note = notes != null && this.place < notes.length ? notes[this.place] : null;
        return note != null && note.serial == this.serial ? note : null;
    }
}
