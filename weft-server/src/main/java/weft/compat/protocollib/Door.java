package weft.compat.protocollib;

import io.netty.channel.Channel;
import javax.annotation.Nullable;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import weft.Switch;
import weft.Weft;
import weft.net.NetLoops;

/**
 * Knows the channel that a connection had before ProtocolLib put its proxy there. This is an object of its own because
 * ProtocolLib finds the field of the channel by its type: a second one in {@link net.minecraft.network.Connection} could be
 * mistaken for it.
 */
public final class Door {

    private static final Switch SINGLE = Switch.of("protocollib.single", true);

    @Nullable
    private volatile Channel real;
    private volatile boolean playing;
    @Nullable
    private volatile Injection injection;
    @Nullable
    private volatile Channel foreign; // no proxy that is known

    /** How many packets for this connection the server thread still has to give to the proxy for others. Written with the lock of this object. */
    private volatile int kept;

    /** With the lock of this object, see {@link weft.net.TapeConnection#keep}. Returns how many there are now. */
    public int addKept(final int change) {
        return this.kept += change;
    }

    public boolean hasKept() {
        return this.kept != 0;
    }

    /** The connection is open. */
    public void open(final Channel channel) {
        this.real = channel;
    }

    /** Event loop: from now on packets of this phase are encoded. */
    public void setPlaying(final boolean playing) {
        this.playing = playing;
    }

    boolean isPlaying() {
        return this.playing;
    }

    /**
     * @param seen what is in the connection now
     * @return null if that is not a proxy of a ProtocolLib that Weft knows, around exactly the channel of the beginning
     */
    @Nullable
    public Injection injection(final Channel seen) {
        final Injection injection = this.injection;
        if (injection != null && injection.proxy == seen) {
            return injection;
        }
        final Channel real = this.real;
        if (seen == real || real == null || seen == null || seen == this.foreign) {
            return null;
        }
        final Injection found = ProtocolLib.injection(seen, real);
        if (found == null) {
            this.foreign = seen;
        } else {
            this.injection = found;
        }
        return found;
    }

    /** The channel that a promise for a packet has to belong to that is given to {@code seen}, null if that is not known. */
    @Nullable
    public Channel behind(final Channel seen) {
        final Injection injection = this.injection(seen);
        return injection == null ? null : injection.real;
    }

    /** Whether there is no proxy. If there was one, its ProtocolLib has gone, and must not stay in memory until the player leaves. */
    private boolean isOpen(final Channel seen) {
        if (seen != this.real) {
            return false;
        }
        if (this.injection != null) {
            this.injection = null;
        }
        if (this.foreign != null) {
            this.foreign = null;
        }
        return true;
    }

    /**
     * Any thread but the event loop.
     *
     * @return null if the packet has to be given to {@code seen}. Otherwise ProtocolLib has nothing to do with it, and it may
     *     go to the event loop and to the channel directly.
     */
    @Nullable
    public Injection past(final Channel seen, final Packet<?> packet) {
        if (this.isOpen(seen)) {
            return null;
        }
        final Injection injection = this.injection(seen);
        if (injection == null) {
            if (this.real != null) {
                NetLoops.sendsSingly();
            }
            return null;
        }
        if (!SINGLE.on() || !ProtocolLib.SWITCH.on() || !this.playing || !injection.isUnmarked()) {
            return null;
        }
        // Weft start - quiet
        final Object type = injection.library.type(packet.getClass());
        if ((packet instanceof final ClientboundBundlePacket bundle && PairingRound.SWITCH.on() ? injection.library.whoListens(injection.manager, bundle)
            : injection.library.whoListens(injection.manager, type)) != ProtocolLib.NOBODY) {
            final weft.compat.quiet.QuietPackets quiet = injection.library.quiet(injection.manager);
            if (quiet != null) quiet.called(type, 1);
            return null;
        }
        // Weft end - quiet
        if (Weft.VERIFY) {
            injection.verifyNobody(packet);
        }
        return injection;
    }

    /** Whether {@link #past} would let packets of this class go to the channel directly, as it looks now. Any thread, nobody is called. */
    public boolean letsPast(final Channel seen, final Class<?> packets) {
        if (this.isOpen(seen) || !SINGLE.on() || !ProtocolLib.SWITCH.on() || !this.playing) {
            return false;
        }
        final Injection injection = this.injection(seen);
        return injection != null && injection.isUnmarked() && injection.library.whoListens(injection.manager, injection.library.type(packets)) == ProtocolLib.NOBODY;
    }

    /** The same for this packet, which is going to take that way. */
    public boolean letsPast(final Channel seen, final Packet<?> packet) {
        if (!this.letsPast(seen, packet.getClass())) {
            return false;
        }
        final Injection injection = this.injection;
        if (packet instanceof final ClientboundBundlePacket bundle && PairingRound.SWITCH.on() && injection.library.whoListens(injection.manager, bundle) != ProtocolLib.NOBODY) {
            return false;
        }
        if (Weft.VERIFY) {
            injection.verifyNobody(packet);
        }
        return true;
    }

    /** The same for a packet whose listeners are known to do nothing with it. */
    public boolean letsQuietPast(final Channel seen, final Packet<?> packet) {
        if (this.isOpen(seen) || !SINGLE.on() || !ProtocolLib.SWITCH.on() || !this.playing) {
            return false;
        }
        final Injection injection = this.injection(seen);
        if (injection == null || !injection.isUnmarked()) {
            return false;
        }
        if (Weft.VERIFY) {
            injection.verifyNobody(packet);
        }
        return true;
    }

    /** The same for a flush, with which ProtocolLib never has anything to do. */
    @Nullable
    public Injection pastFlush(final Channel seen) {
        return this.isOpen(seen) || !SINGLE.on() || !ProtocolLib.SWITCH.on() ? null : this.injection(seen);
    }
}
