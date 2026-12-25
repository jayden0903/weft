package weft.compat.grim;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedList;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * Loops of GrimAC that go over much and find little, see {@link LoopPart} for how this gets into it.
 *
 * <p><b>Boxes.</b> For every movement of a player GrimAC counts the entities that touch the box around the way he went. For that it computes the
 * box of each entity he sees, from the last two steps of its way, its type, its pose and its attributes. Here each entity keeps an area it
 * cannot have left, and how far it can reach out of it at most. If that is not near the player, the exact box is not computed. GrimAC itself
 * counts, with its own exact boxes, whatever is near. An entity that has arrived where it was sent takes no more steps.</p>
 *
 * <p><b>Tasks.</b> What GrimAC does when the client answers waits in a list in the order of the packets. At every answer it goes over all that
 * is due now and all that is due with the next answer. {@link Tasks} is the same list with the numbers beside each other in memory.</p>
 */
public final class Loops {

    /** This part of the changes. */
    static final Switch ON = Grim.part("loops");
    public static final Switch BOXES = item("boxes");
    /** Looked at when the classes are loaded, so it does not change in a running server. */
    static final Switch TASKS = item("tasks");

    /** The {@link Crowd}. Needs the boxes. Looked at when the classes are loaded, too. */
    public static final Switch STEPS = BOXES.enabled() ? item("steps") : new Switch("grim.steps", false, false);

    /** See {@link #seen}. */
    public static final Switch AHEAD = item("ahead");
    /** With fewer entities than this there is nothing to gain. */
    public static final int FEW = 8;
    /**
     * Where the sums go that are only made to have looked at something: a value that is never used would not be read at all.
     *
     * <p><b>Ahead.</b> Every player has an object of his own for every other one, and several more behind it. In a crowd these are too many for the caches of the
     * processor, so each of them comes from the main memory whenever it is its turn, and most of the time of these loops is spent on waiting for it. The processor can wait
     * for ten of them at once, but only if it knows early enough which ones come next, and between two entities there is too much to do for that. So a short loop goes
     * over all of them first and only reads one number of each. It changes nothing, and it reads on the thread that is going to read the same in a moment.</p>
     */
    public static int seen;

    /** Places further out than this are not kept: there the numbers get coarse, and the {@link #reach margin} has to be larger than their steps. */
    public static final double LIMIT = 1.0E9;

    private Loops() {
    }

    private static Switch item(final String name) {
        final Switch own = Grim.part(name);
        return ON.enabled() ? own : new Switch(own.name(), false, own.tested());
    }

    /**
     * How far an entity can reach to each side of the place it is at.
     *
     * <p>The widest are the dragon with 16 blocks and the ghasts with 4; babies are never wider. Slimes, magma cubes and phantoms, whose size
     * is a number of their own, are not asked for here. The last summand is a margin: 1/32 for what GrimAC adds for old clients, another
     * 1/32 for how these round places, and the rest for the rounding of doubles below {@link #LIMIT}.</p>
     *
     * @param widest whether this is the dragon
     * @return 0 if there is no bound to work with
     */
    public static double reach(final boolean widest, final double scale) {
        final double reach = (widest ? 8.0 : 2.0) * Math.abs(scale) * 1.001 + 0.5;
        return reach < 1000.0 ? reach : 0.0; // also for what is not a number
    }

    /** Verify mode: the exact box of an entity that was left out as too far away. */
    public static void checkFar(final boolean touches, final Object entity) {
        Verify.check("grim.boxes", !touches, () -> entity.getClass().getSimpleName() + " was left out and touches the player");
    }

    /** Verify mode: one more step of an entity that rests has to change nothing. */
    public static void checkRest(final boolean rests, final Object entity) {
        Verify.check("grim.rests", rests, () -> entity.getClass().getSimpleName() + " was at rest and moved on");
    }

    /** Verify mode: the place of an entity that takes its steps later, beside one that took them in time. */
    public static void checkSteps(final boolean same, final Object entity) {
        Verify.check("grim.steps", same, () -> entity.getClass().getSimpleName() + " is at another place than with every step in time");
    }

    /** Verify mode: somebody rides on an entity although nobody has mounted one. */
    public static void checkNobody(final boolean carries) {
        Verify.check("grim.carries", !carries, () -> "an entity has passengers");
    }

    /** Verify mode: how many of those that were listed as near touch the player, and how many of all. */
    public static void checkNear(final int listed, final int touching) {
        Verify.check("grim.near", listed == touching, () -> listed + " of " + touching + " that touch the player");
    }

    /**
     * Tasks with the number of the answer they wait for, in the order they were added. Only used under the lock of the object it belongs to.
     *
     * <p>They lie in short pieces that are thrown away when they are empty: a quarter of the garbage of a list of pairs. One array for all makes
     * none, but it is old for the garbage collector, which wants to know of every reference written into an old object. Measured with 100
     * players, both cost the same, a sixth less than the list; most of the time goes into the tasks themselves.</p>
     */
    public static final class Tasks {

        private static final int LENGTH = 16;
        /**
         * A piece that is used up does not refer to the next one any more. The collector looks after old objects rarely, and until then everything that an old one refers to counts
         * as needed, dead or not: one such piece kept all pieces that ever came after it with all tasks in them, and every collection copied them to the old objects again.
         */
        private static final Switch CUT = weft.net.Tape.CUT;

        /** What waits lies between {@link #from} and {@link #end}. A piece in the list is never empty. */
        private static final class Piece {

            final int[] numbers = new int[LENGTH];
            // not Runnable[], where every write asks whether the object is one
            final Object[] tasks = new Object[LENGTH];
            int from;
            int end;
            Piece next;
        }

        private Piece first;
        private Piece last;

        /** Verify mode: the same tasks as GrimAC keeps them. */
        private final LinkedList<Waiting> compared = Weft.VERIFY ? new LinkedList<>() : null;

        private record Waiting(int number, Runnable task) {
        }

        public void add(final int number, final Runnable task) {
            Piece piece = this.last;
            if (piece == null || piece.end == LENGTH) {
                piece = new Piece();
                if (this.last == null) {
                    this.first = piece;
                } else {
                    this.last.next = piece;
                }
                this.last = piece;
            }
            piece.numbers[piece.end] = number;
            piece.tasks[piece.end++] = task;
            if (this.compared != null) {
                this.compared.add(new Waiting(number, task));
            }
        }

        /**
         * Moves what is due with this answer to the end of {@code due}. From the front up to the first task that waits for an answer after the
         * next one; those that wait for the next one stay where they are.
         */
        @SuppressWarnings("unchecked")
        public void take(final int answer, final ArrayList<Runnable> due) {
            final int before = due.size();
            final int next = answer + 1;
            Piece previous = null;
            for (Piece piece = this.first, after; piece != null; piece = after) {
                after = piece.next;
                final int end = piece.end;
                int at = piece.from;
                int kept = 0;
                for (; at < end; ++at) {
                    final int number = piece.numbers[at];
                    if (next < number) {
                        break;
                    }
                    if (number == next) {
                        ++kept;
                    } else {
                        ((ArrayList<Object>) (ArrayList<?>) due).add(piece.tasks[at]);
                    }
                }
                if (at == end && kept == 0) {
                    // nothing left in it
                    if (previous == null) {
                        this.first = piece.next;
                    } else {
                        previous.next = piece.next;
                    }
                    if (this.last == piece) {
                        this.last = previous;
                    }
                    if (CUT.on()) {
                        piece.next = null;
                    }
                } else {
                    close(piece, at, kept, next);
                    previous = piece;
                }
                if (at < end) {
                    break;
                }
            }
            if (this.compared != null) {
                this.compare(answer, due.subList(before, due.size()));
            }
        }

        /** Of the places before {@code to}, only those that wait for {@code next} are still needed: they move up to it, in their order. */
        private static void close(final Piece piece, final int to, final int kept, final int next) {
            final int from = piece.from;
            final int first = to - kept;
            if (first == from) {
                return; // nothing was taken
            }
            for (int at = to - 1, put = to; put > first; --at) {
                if (piece.numbers[at] == next) {
                    --put;
                    if (put != at) {
                        piece.numbers[put] = next;
                        piece.tasks[put] = piece.tasks[at];
                    }
                }
            }
            Arrays.fill(piece.tasks, from, first, null);
            piece.from = first;
        }

        private int size() {
            int size = 0;
            for (Piece piece = this.first; piece != null; piece = piece.next) {
                size += piece.end - piece.from;
            }
            return size;
        }

        private void compare(final int answer, final java.util.List<Runnable> due) {
            final ArrayList<Runnable> expected = new ArrayList<>();
            for (final var all = this.compared.iterator(); all.hasNext(); ) {
                final Waiting waiting = all.next();
                if (answer + 1 < waiting.number) {
                    break;
                }
                if (answer != waiting.number - 1) {
                    expected.add(waiting.task);
                    all.remove();
                }
            }
            final int left = this.size();
            boolean same = expected.size() == due.size() && this.compared.size() == left;
            for (int i = 0; same && i < expected.size(); ++i) {
                same = expected.get(i) == due.get(i);
            }
            Verify.check("grim.tasks", same, () -> "answer " + answer + ": " + due.size() + " tasks due instead of " + expected.size() + ", " + left + " left instead of " + this.compared.size());
        }
    }
}
