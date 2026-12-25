package weft.area;

import weft.lane.Lane;
import weft.lane.PluginChannels;

/**
 * What code of plugins does in the ticks of an area: how much of the time is theirs, how often it is called, and how many packets a plugin wants to see. All of that runs on the server thread, whoever
 * runs the area. For an area thread each call is a hand-over: it stands, the server thread has to notice it and to fetch what the caller had in its caches; and each packet for ProtocolLib is put down and
 * asked one by one later. So a <b>loud</b> area is over sooner if the server thread runs it itself, see {@link Allot}.
 *
 * <p>Means over the last ticks. Written by whoever runs the area, read by the server thread while it rests.</p>
 */
final class Loud {

    /** Of the newest tick in the means. */
    private static final double NEW = 1.0 / 8.0;
    /** Of calls or packets in a tick: less than one in twenty ticks. */
    private static final double SOME = 0.05;

    /** Nanoseconds of a tick, on one thread: the server's own code, and that of plugins. */
    double own;
    double plugins;
    /** Calls of listeners, and packets that only the server thread may send. */
    double calls;
    double packets;
    private boolean known;

    // of the tick that runs: since begin, and the sums of its parts
    private boolean counts;
    private double ownNow;
    private double pluginsNow;
    private double callsNow;
    private double packetsNow;
    private long start;
    private long waited;
    private long served;
    private long called;
    private long put;

    /** Whoever runs the area begins with its tick, or with the second half of it. While nobody asks the areas, nobody counts the calls either: such a tick is left out. */
    void begin(final Here here) {
        this.counts = Areas.isAsking();
        this.start = System.nanoTime();
        this.waited = here.ofAreaThread ? here.waited : Lane.othersNanos();
        this.served = here.ofAreaThread ? here.served : Lane.listenerNanos();
        this.called = here.ofAreaThread ? here.calls : Lane.opened();
        this.put = here.ofAreaThread ? here.put : PluginChannels.asked();
    }

    /** What this thread does in the area from now on does not count: the half is over, or packets come that the server thread leaves for the end of the tick. */
    void pause(final Here here) {
        if (!this.counts) {
            return;
        }
        this.counts = false;
        final long time = System.nanoTime() - this.start;
        final long waited = (here.ofAreaThread ? here.waited : Lane.othersNanos()) - this.waited;
        final long served = (here.ofAreaThread ? here.served : Lane.listenerNanos()) - this.served;
        // An area thread stands while the listeners run. The server thread runs them itself, but it also serves others.
        this.ownNow += time - waited - (here.ofAreaThread ? 0L : served);
        this.pluginsNow += served;
        this.callsNow += (here.ofAreaThread ? here.calls : Lane.opened()) - this.called;
        this.packetsNow += (here.ofAreaThread ? here.put : PluginChannels.asked()) - this.put;
    }

    /** The tick is over. */
    void end() {
        if (this.ownNow > 0.0) {
            this.add(this.ownNow, this.pluginsNow, this.callsNow, this.packetsNow);
        }
        this.ownNow = this.pluginsNow = this.callsNow = this.packetsNow = 0.0;
    }

    /** Nobody has counted here yet: a team has run it since it is there, or its land is new. */
    boolean isUnknown() {
        return !this.known;
    }

    /** Whether plugins hear anything here that counts. The means come close to nothing, but never get there. */
    boolean isAny() {
        return this.calls > SOME || this.packets > SOME;
    }

    void add(final double own, final double plugins, final double calls, final double packets) {
        final double part = this.known ? NEW : 1.0;
        this.known = true;
        this.own += (Math.max(0.0, own) - this.own) * part;
        this.plugins += (plugins - this.plugins) * part;
        this.calls += (calls - this.calls) * part;
        this.packets += (packets - this.packets) * part;
    }

    /** An area has become a part of this one. */
    void join(final Loud other) {
        this.own += other.own;
        this.plugins += other.plugins;
        this.calls += other.calls;
        this.packets += other.packets;
        this.known |= other.known;
    }

    @Override
    public String toString() {
        return String.format(java.util.Locale.ROOT, "%.2f ms of plugins in %.0f calls, %.0f packets for them", this.plugins / 1.0E6, this.calls, this.packets);
    }
}
