package weft.area;

/**
 * What the server does about threads if nobody has set an option: one thread runs the tick, in Paper's order. Areas and teams have to be turned on ({@code -Dweft.areas=true -Dweft.team=true}). How many
 * threads they get then depends on the number of processors that Java may use, in a container those that the container has.
 *
 * <table>
 * <tr><th>processors</th><th>threads besides the server thread, where areas are on</th></tr>
 * <tr><td>1 to 3</td><td>all but one</td></tr>
 * <tr><td>4</td><td>2</td></tr>
 * <tr><td>5 to 8</td><td>3</td></tr>
 * <tr><td>9 and more</td><td>5</td></tr>
 * </table>
 *
 * <p>What they bring depends on the server. On 4 virtual processors the fight of 100 players with many plugins took 27 instead of 24 ms per tick. On 8 it took 16 instead of 14 ms, and with 150 players 28
 * instead of 29, although a town was 1.6 to 1.8 times and 60 players far apart 2.7 times as fast with 4 threads. On a desktop machine with 18 processors, 6 of them fast, 6 threads were best for a crowd:
 * 1.2 times in the fight, 1.9 and 2.2 times in towns. No server with 16 processors or more has been measured, so nobody gets them without asking.</p>
 */
public final class Defaults {

    static final int CORES = Runtime.getRuntime().availableProcessors();
    /** Whether areas and teams are on if nobody says anything. */
    public static final boolean PARALLEL = false;
    static final int HELPERS = helpers(CORES);

    private Defaults() {
    }

    static int helpers(final int cores) {
        return cores < 4 ? cores - 1 : cores == 4 ? 2 : cores <= 8 ? 3 : 5;
    }
}
