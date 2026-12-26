package weft.area;

/**
 * What the server does about threads if nobody has set an option. Areas and teams are on where Java may use 4 processors or more, in a container those that the container has or is allowed to use, see {@link
 * weft.engine.Processors}. {@code -Dweft.areas=false -Dweft.team=false} turns them off, {@code true} turns them on with fewer.
 *
 * <p>Then the same number of threads helps from the first tick to the last one, whoever is online and whatever they do. The number is not tried out, and only {@link OneThread} sends them away, after an
 * exception. In one crowded place that can cost more than it brings, above all with 4 processors: {@code one-thread=true} is for servers that are nothing else. Which kinds of work a team shares in
 * such a place is still measured, see {@link TeamGain} and {@link weft.team.Worth}.</p>
 *
 * <table>
 * <tr><th>processors</th><th>threads besides the server thread</th><th>that work together in one place, with the server thread</th></tr>
 * <tr><td>1 to 3</td><td>off</td><td></td></tr>
 * <tr><td>4</td><td>2</td><td>3</td></tr>
 * <tr><td>5 to 7</td><td>3</td><td>4</td></tr>
 * <tr><td>8 and more</td><td>5</td><td>4</td></tr>
 * </table>
 *
 * <p>Measured on EPYC with 8 virtual processors, three and five of them, two runs each: 120 players far from each other 18.4 and 18.5 against 15.9 and 15.7 ms per tick. In one place more than three were
 * no help: there the threads of a team wait for each other.</p>
 */
public final class Defaults {

    static final int CORES = weft.engine.Processors.COUNT;
    /** With fewer processors one thread runs the tick. */
    static final int LEAST = 4;
    /** Whether areas and teams are on if nobody says anything. */
    public static final boolean PARALLEL = parallel(CORES);
    /** So many threads help. */
    static final int HELPERS = helpers(CORES);
    /** So many work together in one place at most, with the server thread. */
    static final int TEAM = team(CORES);

    private Defaults() {
    }

    static boolean parallel(final int cores) {
        return cores >= LEAST;
    }

    static int helpers(final int cores) {
        return cores < 4 ? cores - 1 : cores == 4 ? 2 : cores < 8 ? 3 : 5;
    }

    static int team(final int cores) {
        return Math.min(4, Math.max(2, cores - 1));
    }
}
