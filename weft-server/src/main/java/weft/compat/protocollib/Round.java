package weft.compat.protocollib;

import javax.annotation.Nullable;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import weft.Weft;
import weft.area.Here;
import weft.net.Audience;
import weft.net.Roster;
import weft.net.Tape;

/**
 * One packet for many players that some plugin listens to with ProtocolLib. The listeners are called for each player, one
 * after the other, as when the server hands the packet to the event loop of each of them. Players for whom it stays the same
 * share one place on the {@link Tape}.
 *
 * <p>All players get the same object. A listener that changes it for one player changes it for those after him. So the bytes
 * are written from what the packet was when the last player got it, and another content begins another place.</p>
 */
public class Round {

    /** The server thread: the one whose listeners are running. Others may look whether there is one. */
    @Nullable
    private static Round open;

    protected final Tape tape;
    protected final Roster roster;
    protected final Injections all;
    private final Packet<?> packet;
    protected final Object type;
    private final Seen content;
    private long[] bits; // who gets this content
    private boolean any;

    Round(final Tape tape, final Roster roster, final Injections all, final Packet<?> packet, final Object type, final Seen content) {
        this.tape = tape;
        this.roster = roster;
        this.all = all;
        this.packet = packet;
        this.type = type;
        this.content = content;
    }

    /**
     * Something is about to be put on the tape or into the queue of an event loop. If a listener does that, it comes after the
     * packet for the players before, and before the packet for the player it was called for and those after him.
     */
    public static void interrupt() {
        final Round round = open;
        if (round != null && Here.onServerThread() && round.any) { // an area thread is a tick thread too
            round.write();
        }
    }

    void run(final Audience audience, final long[] watched) {
        interrupt(); // a listener of another round is the reason for this one
        final Round outer = open;
        open = this;
        try {
            this.bits = new long[audience.words()];
            this.begin();
            for (int i = 0; i < audience.words(); ++i) {
                for (long word = audience.word(i) & watched[i]; word != 0L; word &= word - 1L) {
                    this.send((i << 6) + Long.numberOfTrailingZeros(word));
                }
            }
        } finally {
            if (this.any) {
                this.write();
            }
            open = outer;
        }
    }

    protected void begin() {
        this.content.read(this.packet);
    }

    /** Whether nothing stands between the listeners and the event loop: something earlier may be waiting, a listener may have thrown somebody out, and so on. */
    protected static boolean isUsual(final ServerGamePacketListenerImpl listener, final Injection injection) {
        final Connection connection = listener.connection;
        return connection.channel == injection.proxy && listener.weft$sendsWithoutFlush() && connection.weft$sendsAtOnce()
            && connection.weft$door.isPlaying() && injection.isUnmarked();
    }

    /** He gets the same as the ones before. */
    protected final void add(final int number) {
        this.bits[number >> 6] |= 1L << number;
        this.any = true;
    }

    protected void send(final int number) {
        final ServerGamePacketListenerImpl listener = (ServerGamePacketListenerImpl) this.all.players[number];
        final Connection connection = listener.connection;
        final Injection injection = this.all.injections[number];
        if (!isUsual(listener, injection)) {
            listener.send(this.packet);
            return;
        }
        final Bridge calls = injection.library.calls;
        if (weft.lane.LaneTrace.ON) weft.lane.LaneTrace.packet("asked in a round", this.packet);
        if (Weft.VERIFY) {
            injection.verifyListeners(this.type, this.packet, !(this.content instanceof Move));
        }
        final Object event = calls.callListeners(injection.injector, injection.manager, this.type, this.packet);
        final Object result = calls.packetOf(event);
        if (result == null) {
            return; // cancelled
        }
        final Object marker = calls.markerOf(event);
        if (result != this.packet || marker != null) {
            connection.weft$sendPast(injection, (Packet<?>) result, null, false, marker == null ? null : () -> calls.sent(injection.processor, event, marker), 0);
            return;
        }
        if (!this.content.sameAs(this.packet)) {
            if (this.any) {
                this.write();
            }
            this.content.read(this.packet);
        }
        this.add(number);
    }

    private void write() {
        final Audience audience = Audience.of(this.bits);
        java.util.Arrays.fill(this.bits, 0L);
        this.any = false;
        this.writeFor(audience);
    }

    protected void writeFor(final Audience audience) {
        this.content.write(this.tape, this.roster, audience);
    }
}
