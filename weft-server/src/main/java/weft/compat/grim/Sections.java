package weft.compat.grim;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The land that GrimAC remembers for each player. It reads every section of every chunk that a player is sent, and keeps it for this player alone: with two hundred of them
 * in one place the same blocks lie two hundred times in memory, more than everything else of the server together. Here players who were sent the same share one. Whoever gets
 * a change of a block takes a copy first, at the place where GrimAC asks for one anyway.
 *
 * <p>Holds nothing: a section that no player has any more is gone with the next collection.</p>
 */
public final class Sections {

    public static final Switch SWITCH = Grim.part("land");
    public static final boolean VERIFY = Weft.VERIFY;

    private static final class Place extends WeakReference<Object> {
        final Long sum;

        Place(final Long sum, final Object section) {
            super(section, GONE);
            this.sum = sum;
        }
    }

    private static final ReferenceQueue<Object> GONE = new ReferenceQueue<>();
    private static final ConcurrentHashMap<Long, Place> PLACES = new ConcurrentHashMap<>();

    private Sections() {
    }

    /** One that is the same as the given one: the first that was seen, as long as somebody has it. Two that only have the same sum stay apart. */
    public static Object common(final long sum, final Object section, final BiPredicate<Object, Object> same) {
        for (Object gone; (gone = GONE.poll()) != null; ) {
            PLACES.remove(((Place) gone).sum, gone);
        }
        final Long key = sum;
        Place mine = null;
        while (true) {
            final Place there = PLACES.get(key);
            final Object other = there == null ? null : there.get();
            if (other != null) {
                // another class: from before the plugin was loaded again
                return other.getClass() == section.getClass() && same.test(other, section) ? other : section;
            }
            if (mine == null) {
                mine = new Place(key, section);
            }
            if (there == null ? PLACES.putIfAbsent(key, mine) == null : PLACES.replace(key, there, mine)) {
                return section;
            }
        }
    }

    public static long mix(final long sum, final long next) {
        final long mixed = (sum ^ next) * 0x9E3779B97F4A7C15L;
        return mixed ^ mixed >>> 32;
    }

    static int size() {
        return PLACES.size();
    }

    public static void check(final String what, final boolean same) {
        Verify.check(what, same, () -> "");
    }
}
