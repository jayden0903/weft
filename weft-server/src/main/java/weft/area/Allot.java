package weft.area;

import java.util.ArrayList;
import java.util.List;
import weft.Switch;
import weft.lane.HandOver;

/**
 * Who runs which area. The areas in which plugins hear nearly every turn belong to the server thread: it has to run that code anyway, and an area thread would only stand beside it. All others are for whoever
 * has time.
 *
 * <p>The server thread takes an area if the tick is over sooner then, by what the last ticks have cost ({@link Loud}). So it takes the only area whenever plugins hear anything there, and leaves one of
 * several to others if it has enough to do with the rest.</p>
 */
final class Allot {

    /** Off: whoever comes first runs the area, the dearest first. */
    private static final Switch SWITCH = Switch.of("areas.allot", true);
    /** The same for a packet that is put down for the server thread: it is asked for on its own, and everything for the same player has to wait behind it. */
    private static final double PACKET = Long.getLong("weft.lane.packetNanos", 400L);

    /** Off: whose calls nobody has counted yet is taken for one without any. */
    private static final Switch RIDDLES = Switch.of("areas.riddles", true);
    /** Nanoseconds of the last tick. */
    private static final long DEAR = 1_000_000L;

    private Allot() {
    }

    /**
     * A dear area whose calls nobody has counted yet, because a team has run it in all of its ticks. If one thread runs it now, that has to be the server thread: for it the listeners of a hundred players are
     * calls as on Paper, and for an area thread they are hundreds of times in which two threads wait for each other. Afterwards it is known.
     */
    static boolean isRiddle(final Area area) {
        return area.loud.isUnknown() && area.cost > DEAR && RIDDLES.on();
    }

    /**
     * Takes those of the server thread out of the list.
     *
     * @param areas   the dearest first
     * @param threads with the server thread
     */
    static List<Area> takeLoud(final List<Area> areas, final int threads) {
        if (threads == 1 || !SWITCH.on()) {
            return List.of();
        }
        final Loud[] loads = new Loud[areas.size()];
        for (int i = 0; i < loads.length; ++i) {
            loads[i] = areas.get(i).loud;
        }
        final boolean[] own = ofServerThread(loads, threads, HandOver.price());
        final List<Area> taken = new ArrayList<>();
        for (int i = loads.length - 1; i >= 0; --i) {
            if (own[i] || isRiddle(areas.get(i))) {
                taken.add(areas.remove(i));
            }
        }
        return taken.reversed();
    }

    /**
     * For each area whether the server thread runs it itself.
     *
     * @param call what a call of an area thread costs more than one of the server thread, see {@link HandOver#price}
     */
    static boolean[] ofServerThread(final Loud[] loads, final int threads, final double call) {
        final boolean[] own = new boolean[loads.length];
        double main = 0.0; // for the server thread, whatever it runs itself
        double all = 0.0; // for all threads together
        final List<Integer> loud = new ArrayList<>();
        for (int i = 0; i < loads.length; ++i) {
            final double given = given(loads[i], call);
            main += loads[i].plugins + given;
            all += loads[i].own + loads[i].plugins + 2.0 * given;
            if (given > 0.0) {
                loud.add(i);
            }
        }
        loud.sort((a, b) -> Double.compare(given(loads[b], call) * (1.0 + loads[a].own), given(loads[a], call) * (1.0 + loads[b].own))); // the most calls for its work first
        for (final int i : loud) {
            final double now = Math.max(Math.max(main, all / threads), longest(loads, own, call));
            final double mainThen = main + loads[i].own - given(loads[i], call);
            final double allThen = all - 2.0 * given(loads[i], call);
            own[i] = true;
            if (Math.max(Math.max(mainThen, allThen / threads), longest(loads, own, call)) <= now) {
                main = mainThen;
                all = allThen;
            } else {
                own[i] = false;
            }
        }
        return own;
    }

    private static double given(final Loud load, final double call) {
        return load.calls * call + load.packets * PACKET;
    }

    /** The one of the others that takes an area thread the longest. */
    private static double longest(final Loud[] loads, final boolean[] own, final double call) {
        double most = 0.0;
        for (int i = 0; i < loads.length; ++i) {
            if (!own[i]) {
                most = Math.max(most, loads[i].own + loads[i].plugins + given(loads[i], call));
            }
        }
        return most;
    }
}
