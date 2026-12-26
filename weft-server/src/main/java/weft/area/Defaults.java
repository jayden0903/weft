package weft.area;

/**
 * What the server does about threads if nobody has set an option. Areas and teams are on where Java may use 4 processors or more, in a container those that the container has or is allowed to use, see {@link
 * weft.engine.Processors}. {@code -Dweft.areas=false -Dweft.team=false} turns them off, {@code true} turns them on with fewer.
 *
 * <p>They help from the start on, as soon as somebody is online. Where all players are in one place it is tried whether ticks are shorter without them, and if so they go until that is over, see {@link
 * HelperGain}. While none of them helps nothing is cut into areas, and everything runs in Paper's order. With {@code -Dweft.areas.gain.first=false} the server begins without them, and they come after a trial
 * has shown that they make ticks shorter.</p>
 *
 * <table>
 * <tr><th>processors</th><th>helpers that are compared, besides the server thread</th><th>once they are gone they are tried again when a tick takes the server thread alone</th></tr>
 * <tr><td>1 to 3</td><td>off</td><td></td></tr>
 * <tr><td>4</td><td>0, 1, 2</td><td>30 ms, for 15 seconds and more, or for 2 if the players are far apart</td></tr>
 * <tr><td>5 to 7</td><td>0, 1, 3</td><td>30 ms, for 15 seconds and more, or for 2 if the players are far apart</td></tr>
 * <tr><td>8 and more</td><td>0, 1, 3, 5</td><td>6 ms</td></tr>
 * </table>
 *
 * <p>What they bring depends on the server. This was measured while the server still began without them. Measured on two equal machines at the same time (EPYC, virtual processors, 2 to 7 pairs of runs each, trials included), on against off:</p>
 * <ul>
 * <li>8 processors: 120 players far from each other 21 instead of 81 ms per tick, 20 of them 5.8 instead of 14.5 ms, a town of 100 4.9 instead of 8.2 ms (from 1.3 to 2 times as fast)</li>
 * <li>4 processors: 120 players far from each other 35 to 46 instead of 77 ms. Everything with ticks below 30 ms runs as without helpers</li>
 * <li>A fight of 100 in one place with many plugins: nothing is won. With 8 processors ticks were 3 % longer on average, single pairs differ by up to 19 %. With 4 they were equal</li>
 * <li>An empty server: equal</li>
 * </ul>
 */
public final class Defaults {

    static final int CORES = weft.engine.Processors.COUNT;
    /** With fewer processors one thread runs the tick. */
    static final int LEAST = 4;
    /** Whether areas and teams are on if nobody says anything. */
    public static final boolean PARALLEL = parallel(CORES);
    /** So many threads help at first. */
    static final int HELPERS = helpers(CORES);

    /** Off: always {@link #HELPERS}, whatever that brings. See {@link HelperGain}. */
    static final weft.Switch GAIN = weft.Switch.of("areas.gain", true);

    private Defaults() {
    }

    static boolean parallel(final int cores) {
        return cores >= LEAST;
    }

    static int helpers(final int cores) {
        return cores < 4 ? cores - 1 : cores == 4 ? 2 : 3;
    }

    /** Then helpers stay asleep until ticks are long, see {@link HelperChoice}. */
    static boolean areFew(final int cores) {
        return cores < 8;
    }

    /** So many can be chosen by what is measured. */
    static int most(final int cores) {
        return cores < 8 ? helpers(cores) : 5;
    }

    /** The numbers of threads that are compared, the smallest first. */
    static int[] numbers(final int cores) {
        return java.util.stream.IntStream.of(0, 1, 2, 3, 5).filter(number -> number == 0 || number <= most(cores) && (number != 2 || most(cores) == 2)).toArray();
    }
}
