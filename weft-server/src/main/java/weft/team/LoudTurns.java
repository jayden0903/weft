package weft.team;

import java.util.Arrays;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.LingeringPotionSplashEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import weft.Switch;

/**
 * The <b>loud</b> turns of a pass: those that will call plugins, or that are code of one. Only the server thread may do that, so only it takes them, one after the other in the order of the list, while the
 * others go on with quiet turns. If the next one still has to wait for turns before it, the server thread takes quiet ones too.
 *
 * <ul>
 * <li>Entities of a plugin's class, or with goals of one: nobody knows what they touch, so the others stand still during such a turn ({@link #ALONE}). They do not have to be done with
 * everything before it, as for a fence, they only end the turn that they are at</li>
 * <li>Projectiles that may hit something in this tick, if a plugin listens to that</li>
 * <li>Kinds of which plugins hear many turns</li>
 * <li>Players who are about to call a plugin, see {@link PlayerCalls}</li>
 * </ul>
 *
 * <p>In the {@link Plan} a loud turn is like any other: whoever can touch the same thing keeps the order of the list. Who is missed here is quiet and calls, and the server thread comes when its turn is
 * over.</p>
 *
 * <p>Written by whoever makes the plan, read by all while the turns run.</p>
 */
final class LoudTurns {

    /** Off by default until a town shows its gain as well as a fight does. The other three do nothing without it. */
    static final Switch SWITCH = Switch.of("team.loud", false);
    /** Listeners of the main thread stop the others only when they ask for more than the turn may touch by the plan. */
    private static final Switch BOX = Switch.of("lane.box", true);
    /** The two rules below for a pass without loud turns as well: who picks something up while a plugin hears it does not make everybody rest. */
    private static final Switch QUIET_PASS = Switch.of("lane.box.always", true);
    /** The same for listeners that it runs for a quiet turn of another thread. */
    private static final Switch CALLS = Switch.of("lane.box.calls", true);
    /** Off: every projectile is loud whose hits a plugin hears, whether anything is in its way or not. */
    private static final boolean AIMS = !"false".equals(System.getProperty("weft.team.loud.aims"));

    static final byte QUIET = 0;
    /** The server thread runs it beside the others. */
    static final byte BESIDE = 1;
    /** The others stand still meanwhile. */
    static final byte ALONE = 2;
    /** It is no loud turn, everybody before it has to be done, see {@link Plan#fence}. */
    static final byte FENCE = 3;

    /** Whether there are loud turns in this pass. If not, whoever is a plugin's is a fence. */
    boolean on;
    /** Whether listeners leave the others alone as long as they can, in turns of the main thread and in those of others. */
    boolean box;
    boolean boxCalls;
    private boolean hits;
    /** What is known of each place. */
    byte[] how = {};
    /** Loud turns, and those that are waited for before one of them. */
    private boolean[] first = {};
    /** The loud ones in the order of the list. */
    int[] places = new int[64];
    int count;
    /** The one that comes next. Server thread. */
    int next;
    /** So much of the quiet turns is for the server thread, the others share the rest. */
    private double part;

    /** Server thread, before a pass or a plan that is made ahead for one. */
    void prepare(final int size, final int capacity, final double part) {
        this.on = SWITCH.on();
        this.box = (this.on || QUIET_PASS.on()) && BOX.on();
        this.boxCalls = this.box && CALLS.on();
        this.hits = this.on && (has(ProjectileHitEvent.getHandlerList()) || has(PotionSplashEvent.getHandlerList()) || has(LingeringPotionSplashEvent.getHandlerList()) || has(EntityDamageEvent.getHandlerList()));
        if (this.how.length < capacity) {
            this.how = new byte[capacity];
            this.first = new boolean[capacity];
        } else {
            Arrays.fill(this.how, 0, size, QUIET);
        }
        this.count = this.next = 0;
        this.part = part;
    }

    private static boolean has(final HandlerList handlers) {
        return handlers.getRegisteredListeners().length != 0;
    }

    /** Who that is on a card has these {@link Cards#BITS bits}. */
    byte of(final Kind kind, final int bits) {
        if (kind.fence) {
            return FENCE;
        } else if (kind.ofPlugin) {
            return this.on ? ALONE : FENCE;
        } else if (!this.on) {
            return QUIET;
        } else if ((bits & Cards.OF_PLUGIN) != 0) {
            return ALONE;
        }
        return this.hits && kind.group == Kind.PROJECTILE || kind.isHeard ? BESIDE : QUIET;
    }

    /** Whether it depends on what is in its way that this turn is loud. */
    boolean aims(final int place, final Kind kind) {
        return AIMS && this.how[place] == BESIDE && kind.group == Kind.PROJECTILE && !kind.isHeard;
    }

    /** Collects the loud ones when it is known of all places what they are. */
    void collect(final int size) {
        this.count = 0;
        if (!this.on) {
            return;
        }
        for (int i = 0; i < size; ++i) {
            if (this.how[i] == BESIDE || this.how[i] == ALONE) {
                if (this.count == this.places.length) {
                    this.places = Arrays.copyOf(this.places, this.count * 2);
                }
                this.places[this.count++] = i;
            }
        }
    }

    /** Whoever is waited for before a loud turn has his first, so that the server thread does not have to wait for the next one. */
    void hurry(final Plan plan) {
        for (int i = plan.size - 1; i >= 0; --i) { // who waits is behind
            boolean first = false;
            for (int node = plan.followers[i]; node != -1 && !first; node = plan.nextFollower(node)) {
                final int other = plan.followerTurn(node);
                first = this.first[other] || this.how[other] == BESIDE || this.how[other] == ALONE;
            }
            this.first[i] = first;
        }
    }

    boolean isFirst(final int place) {
        return this.first[place];
    }

    /** Where the quiet turns of a thread end if so many are shared. */
    int end(final int thread, final int count, final int threads) {
        final int own = threads == 1 ? count : (int)(count * Math.min(this.part, 1.0 / threads));
        return thread == 0 ? own : own + (int)((long)(count - own) * thread / (threads - 1));
    }

    // ---- how much of a pass the server thread has to do alone. Server thread only

    /** Medians of the last passes: a listener that has once taken as long as ten passes says nothing about the next one. */
    static final class Share {
        private double loud;
        private double quiet;

        void took(final long loud, final long quiet) {
            this.loud = step(this.loud, loud);
            this.quiet = step(this.quiet, quiet);
        }

        private static double step(final double median, final double now) {
            return median == 0.0 ? now : now > median ? Math.min(now, median * 1.05 + 100.0) : Math.max(now, median * 0.95 - 100.0);
        }

        /** The part of the quiet turns after which the server thread is done at the same time as the others. */
        double part(final int threads) {
            return this.quiet <= 0.0 ? 1.0 / threads : Math.max(0.0, ((this.loud + this.quiet) / threads - this.loud) / this.quiet);
        }
    }
}
