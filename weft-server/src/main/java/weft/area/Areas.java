package weft.area;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;
import weft.Switch;
import weft.lane.Lane;
import weft.turn.Turns;

/**
 * The loaded land of the levels in areas that cannot touch each other within a tick, each ticked by one thread.
 *
 * <ul>
 * <li>{@code -Dweft.areas=true}: the levels tick through {@link AreaRun}, and the {@link Gate gates} in the server code ask to whom something
 * belongs. Off is Paper's loop. {@link Defaults} says where it is on without an option</li>
 * <li>{@code -Dweft.areas.divide=false}: every level is one area and the main thread ticks them one after the other, in Paper's order and with Paper's random numbers</li>
 * <li>{@code -Dweft.areas.verify=true} checks the invariants that are too dear for every day: locks of the server at a call, whether the thread
 * may touch what it touches</li>
 * <li>{@code -Dweft.areas.ask=true} the gates ask although one thread runs everything, to see what they cost. The two others include it</li>
 * <li>{@code -Dweft.areas.count=true} counts what the gates were asked, see {@link Counter}</li>
 * </ul>
 */
public final class Areas {

    private static final Logger LOGGER = LogUtils.getLogger();

    public static final Switch SWITCH = Switch.of("areas", Defaults.PARALLEL, OneThread.TOLD);
    /** For fields and lists that have to be kept up to date, and in front of everything that costs something. */
    public static final boolean ENABLED = SWITCH.enabled();
    public static final boolean VERIFY = ENABLED && Boolean.getBoolean("weft.areas.verify");
    static final boolean COUNT = ENABLED && Boolean.getBoolean("weft.areas.count");
    /** The gates ask although only the main thread runs areas: to check them, to count, to see what they cost. */
    private static final boolean ASK = VERIFY || COUNT || Boolean.getBoolean("weft.areas.ask");

    /**
     * Between the front and the end of a tick, while areas can run. Outside of that the main thread is alone, everything is at rest, and no gate
     * asks anything. Written by the main thread while no area runs, so it needs no fence: whoever gets an area sees it.
     */
    private static boolean running;
    /** Off: every level is one area, which the main thread runs in Paper's order. */
    private static final Switch DIVIDE = Switch.of("areas.divide", true);
    private static final java.util.Set<String> REPORTED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static boolean reported;
    /** Whether the gates ask, see {@link #isAsking}. Written like {@link #running}. */
    private static boolean asking;
    /** Nobody helps in this tick, so it is one without areas, in Paper's loop over the levels. Main thread, before anybody asks {@link #divides()}. */
    private static boolean whole;

    private Areas() {
    }

    public static boolean isRunning() {
        return ENABLED && running;
    }

    /**
     * Whether the {@link Gate gates} have anything to ask. If the main thread alone runs all areas, one after the other, every area is at rest but the one it is in,
     * and it may write everywhere: then a gate is one read. An area thread can not {@link Here#enter enter} an area while this is false.
     */
    public static boolean isAsking() {
        return ENABLED && asking;
    }

    /**
     * The front of the tick is over: from now on areas run. Main thread, before the first level ticks.
     *
     * @param parallel whether {@link AreaThread}s run areas in this tick. Without it the gates are asleep. Whoever says true also has to call {@link
     *                 weft.state.Shared#begin} for the levels in which they do, before the first of them gets an area, and {@code Shared.end} when all are done
     */
    public static void begin(final boolean parallel) {
        begin(parallel, false);
    }

    /** @param divided whether some level is more than one area: then every turn and every step has random numbers of its own */
    static void begin(final boolean parallel, final boolean divided) {
        final boolean on = ENABLED && !whole && !OneThread.isOn() && SWITCH.on();
        asking = on && (parallel || ASK);
        Turns.useOwnRandom(divided || Turns.ENTITY_RANDOM.on());
        running = on;
        if (on && !reported && (VERIFY || COUNT || HelperGain.LOG)) {
            reported = true; // for whoever tests
            LOGGER.info("[weft-areas] The levels tick as areas, the gates {}{}{}", asking ? "ask" : "sleep", VERIFY ? ", with checks" : "", COUNT ? ", counting" : "");
        }
    }

    /** Whether levels are cut into areas: {@link AreaRun#tick} instead of Paper's loop over the levels. Asked at the front of a tick. */
    public static boolean divides() {
        return ENABLED && !whole && SWITCH.on() && DIVIDE.on() && weft.state.Shared.SWITCH.enabled() && !OneThread.isOn();
    }

    /** For {@link HelperGain}, at the very front of a tick: while the main thread is alone levels tick as if areas were off. */
    static void stayWhole(final boolean stay) {
        whole = stay;
    }

    static boolean areWhole() {
        return whole;
    }

    public static boolean divides(final ServerLevel level) {
        return divides() && !level.isDebug();
    }

    /** Something is wrong. Each text once. */
    static void report(final String what) {
        if (REPORTED.size() < 200 && REPORTED.add(what)) {
            LOGGER.error("[weft-areas] {}", what, new Throwable());
            OneThread.because(what, null);
        }
    }

    /** For a {@link weft.team.Team}: the gates ask while its members run, whoever runs the areas. Main thread, while it is alone. */
    public static void askInPass(final boolean ask) {
        asking = ENABLED && (ask || ASK && running);
    }

    /** For {@code /weft areas}: each area with the time of its last tick, and what its gates were asked since the last call. Main thread, between ticks. */
    public static List<String> describe() {
        final List<String> lines = new ArrayList<>();
        if (!OneThread.describe().isEmpty()) {
            lines.add(OneThread.describe());
        }
        if (ENABLED && !Crew.isEmpty()) {
            lines.add("Up to " + Crew.most() + " threads can run the tick. Now: " + (SWITCH.on() ? HelperGain.describe() : "areas are off"));
        }
        if (ENABLED) {
            for (final ServerLevel level : MinecraftServer.getServer().getAllLevels()) {
                for (final Area area : level.weft$areas.all()) {
                    lines.add(String.format(Locale.ROOT, "%s: %.2f ms, %d entities, %d players%s", area, area.cost / 1.0E6, area.entityCount(), area.players().size(),
                        weft.team.Team.isWorthwhile() ? ", gain of a team " + area.gain(Crew.parallelism()) : ""));
                    if (area.watch instanceof final Counter counter) {
                        lines.addAll(counter.describe());
                    }
                }
            }
        }
        return lines;
    }

    /** Every area is at rest and stays so until the next {@link #begin}. Main thread. */
    public static void end() {
        if (ENABLED) {
            Lane.over();
            Lane.forgetBox();
            weft.lane.PluginChannels.sendAll();
            running = false;
            asking = false;
        }
    }
}
