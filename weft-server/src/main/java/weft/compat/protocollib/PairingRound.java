package weft.compat.protocollib;

import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.compat.quiet.QuietPackets;
import weft.net.Audience;
import weft.net.Roster;
import weft.net.Tape;

/**
 * An entity comes into the sight of several players, and somebody listens to a packet in the bundle that shows it to them. ProtocolLib
 * makes events for the bundle and for everything in it, for every player, whether somebody listens to that or not. Here only the
 * listeners that are there are called, with the same events in the same order.
 *
 * <p>Without ProtocolLib's help every player has packets of his own, and what a listener does to them is for this player only. So as
 * soon as something has changed, he gets what the listeners have made of it, and the next one new packets.</p>
 */
final class PairingRound extends Round {

    static final Switch SWITCH = Switch.of("protocollib.bundles", true);

    private final Object[] types; // of the parts, null where nobody listens
    private final boolean[] quiet; // verify mode: of the parts, whose listeners should do nothing
    private final boolean heard;
    private final List<Packet<? super ClientGamePacketListener>> kept = new ArrayList<>(); // what nobody can change
    private List<Packet<? super ClientGamePacketListener>> given; // what the listeners get
    private Object marker;

    private PairingRound(final Tape tape, final Roster roster, final Injections all, final ClientboundBundlePacket bundle, final Object[] types, final boolean[] quiet) {
        super(tape, roster, all, bundle, all.library.bundleType, null);
        this.types = types;
        this.quiet = quiet;
        this.heard = types.length > 0 && java.util.Arrays.stream(types).anyMatch(java.util.Objects::nonNull);
        this.given = new ArrayList<>(types.length);
        int i = 0;
        for (final Packet<? super ClientGamePacketListener> part : bundle.subPackets()) {
            this.given.add(part);
            this.kept.add(types[i++] == null ? part : copy(part));
        }
    }

    @SuppressWarnings("unchecked")
    private static Packet<? super ClientGamePacketListener> copy(final Packet<?> packet) {
        return (Packet<? super ClientGamePacketListener>) Values.copy(packet);
    }

    /** Whether {@link #of} makes a round for such a bundle. */
    static boolean takes(final ProtocolLib library, final Object manager, final ClientboundBundlePacket bundle) {
        if (library.calls.hasOutboundListener(manager, library.bundleType)) {
            return false;
        }
        for (final Packet<?> part : bundle.subPackets()) {
            final Object type = library.type(part.getClass());
            if (type == ProtocolLib.UNKNOWN_TYPE || !Values.knows(part.getClass()) && library.whoListens(manager, type) != ProtocolLib.NOBODY) {
                return false;
            }
        }
        return !library.calls.hasAsyncListener(manager, library.bundleType, bundle);
    }

    /**
     * @param about the entity that comes into sight, if the caller knows
     * @return null if ProtocolLib has to do it
     */
    static PairingRound of(final Tape tape, final Roster roster, final Injections all, final Object manager, final ClientboundBundlePacket bundle, @Nullable final Entity about, final Audience audience) {
        final ProtocolLib library = all.library;
        if (!SWITCH.on() || library.calls.hasOutboundListener(manager, library.bundleType)) {
            return null;
        }
        final List<Object> types = new ArrayList<>();
        final boolean[] quiet = new boolean[64];
        for (final Packet<?> part : bundle.subPackets()) {
            final Object type = library.type(part.getClass());
            final int listeners = library.whoListens(manager, type);
            if (type == ProtocolLib.UNKNOWN_TYPE || listeners != ProtocolLib.NOBODY && !Values.knows(part.getClass())) {
                return null;
            }
            final int i = types.size();
            final boolean nothing = listeners != ProtocolLib.NOBODY && i < quiet.length && all.isQuiet(type, QuietPackets.entityId(part), about, audience);
            if (Weft.VERIFY && nothing) { // they are called to see that they do nothing
                quiet[i] = true;
            }
            types.add(listeners == ProtocolLib.NOBODY || nothing && !Weft.VERIFY ? null : type);
        }
        return library.calls.hasAsyncListener(manager, library.bundleType, bundle) ? null : new PairingRound(tape, roster, all, bundle, types.toArray(), quiet);
    }

    @Override
    protected void begin() {
    }

    @Override
    protected void send(final int number) {
        final ServerGamePacketListenerImpl listener = (ServerGamePacketListenerImpl) this.all.players[number];
        final Connection connection = listener.connection;
        final Injection injection = this.all.injections[number];
        if (!isUsual(listener, injection)) {
            listener.send(new ClientboundBundlePacket(this.given));
            this.renew();
            return;
        }
        if (!this.heard) {
            this.add(number);
            return;
        }
        final Bridge calls = injection.library.calls;
        if (this.marker == null) {
            this.marker = calls.newMarker(this.type);
        }
        List<Packet<? super ClientGamePacketListener>> result = null; // only if it is another one
        for (int i = 0; i < this.types.length; ++i) {
            final Packet<? super ClientGamePacketListener> part = this.given.get(i);
            Object after = part;
            if (this.types[i] != null) {
                after = calls.packetOf(calls.callPart(injection.injector, injection.manager, this.types[i], part, this.marker));
                if (Weft.VERIFY && i < this.quiet.length && this.quiet[i]) {
                    Verify.check("quiet.bundles", after == part && Values.same(this.kept.get(i), part), () -> "a listener that should do nothing has changed " + part.type());
                }
                if (result == null && (after != part || !Values.same(this.kept.get(i), part))) {
                    result = new ArrayList<>(this.given.subList(0, i));
                }
            }
            if (result != null && after != null) {
                result.add(cast(after));
            }
        }
        final Object marker = this.marker;
        final boolean marked = calls.isMarked(marker);
        if (result == null && !marked) {
            if (Weft.VERIFY) {
                injection.verifyBundle("protocollib.bundles", this.given);
            }
            this.add(number);
            return;
        }
        final ClientboundBundlePacket own = new ClientboundBundlePacket(result == null ? this.given : result);
        connection.weft$sendPast(injection, own, null, false, marked ? () -> calls.sent(injection.processor, calls.event(injection.injector, this.type, own, marker), marker) : null, 0);
        this.marker = null;
        this.renew();
    }

    @SuppressWarnings("unchecked")
    private static Packet<? super ClientGamePacketListener> cast(final Object packet) {
        return (Packet<? super ClientGamePacketListener>) packet;
    }

    /** What was given to a player stays with him. */
    private void renew() {
        final List<Packet<? super ClientGamePacketListener>> next = new ArrayList<>(this.types.length);
        for (int i = 0; i < this.types.length; ++i) {
            next.add(this.types[i] == null ? this.kept.get(i) : copy(this.kept.get(i)));
        }
        this.given = next;
    }

    @Override
    protected void writeFor(final Audience audience) {
        this.tape.writeSeen(this.roster, audience, new ClientboundBundlePacket(this.kept), true);
    }
}
