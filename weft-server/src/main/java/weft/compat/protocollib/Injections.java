package weft.compat.protocollib;

import javax.annotation.Nullable;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.server.network.ServerPlayerConnection;
import weft.Switch;
import weft.Weft;
import weft.area.Here;
import weft.lane.PluginChannels;
import weft.net.Audience;
import weft.net.Roster;
import weft.net.Tape;
import weft.team.Team;

/** Those players of a {@link Roster} whose connections ProtocolLib watches. */
public final class Injections {

    static final Switch LISTENERS = Switch.of("protocollib.listeners", true);
    /** The same for the packets in {@link Values}, whose listeners often run on the server thread only. That is the thread here. */
    private static final Switch SHOWN = Switch.of("protocollib.values", true);
    private static final Switch QUIET_BUNDLES = Switch.of("quiet.bundles", true);

    final ServerPlayerConnection[] players;
    final Injection[] injections; // by number, null for the others
    private final long[] bits;
    /** Null if there are several, for example while ProtocolLib is reloaded. */
    @Nullable
    private final Object manager;
    final ProtocolLib library;
    @Nullable
    private final weft.compat.quiet.QuietPackets quiet; // Weft - quiet

    private Injections(final ServerPlayerConnection[] players, final Injection[] injections) {
        this.players = players;
        this.injections = injections;
        this.bits = new long[players.length + 63 >> 6];
        Injection any = null;
        boolean several = false;
        for (int i = 0; i < injections.length; ++i) {
            if (injections[i] != null) {
                this.bits[i >> 6] |= 1L << i;
                several |= any != null && any.manager != injections[i].manager;
                any = injections[i];
            }
        }
        this.manager = several ? null : any.manager;
        this.library = any.library;
        this.quiet = several ? null : any.library.quiet(any.manager); // Weft - quiet
    }

    /** @return null if ProtocolLib watches nobody */
    @Nullable
    public static Injections of(final ServerPlayerConnection[] players, final Injection[] injections) {
        for (final Injection injection : injections) {
            if (injection != null) {
                return new Injections(players, injections);
            }
        }
        return null;
    }

    private int whoListens(final Object type) {
        return this.manager == null || !ProtocolLib.SWITCH.on() ? ProtocolLib.OTHER : this.library.whoListens(this.manager, type);
    }

    // Weft start - quiet
    /**
     * Whether ProtocolLib has nothing to do with this kind of packet, one of the constants in {@link Tape}, about this
     * entity: nobody listens, or only those who are known to do nothing with it.
     */
    public boolean ignores(final int kind, final int id, final Audience audience) {
        final Object type = this.library.type(Move.CLASSES[kind]);
        return this.whoListens(type) == ProtocolLib.NOBODY || this.isQuiet(type, id, null, audience);
    }

    /** Whether ProtocolLib has nothing to do with this packet. */
    public boolean ignores(final Packet<?> packet) {
        return this.whoListens(this.library.type(packet.getClass())) == ProtocolLib.NOBODY;
    }

    /** The same for any packet, about this entity if the caller knows one. Any thread: nobody is called. */
    public boolean ignores(final Packet<?> packet, @Nullable final net.minecraft.world.entity.Entity about, final Audience audience) {
        final Object type = this.library.type(packet.getClass());
        if (this.whoListens(type) == ProtocolLib.NOBODY) {
            return !Weft.VERIFY;
        }
        if (this.quiet == null || Weft.VERIFY) { // in verify mode the listeners are called to see that they do nothing
            return false;
        }
        final int move = Move.kind(packet);
        return this.isQuiet(type, move >= 0 ? Move.entityId(move, packet) : weft.compat.quiet.QuietPackets.entityId(packet), about, audience);
    }

    boolean isQuiet(final Object type, final int id, @Nullable final net.minecraft.world.entity.Entity entity, final Audience audience) {
        return this.quiet != null && ProtocolLib.SWITCH.on() && this.quiet.nothingToDo(type, id, entity, audience.size());
    }

    /**
     * Whether nobody does anything with a bundle that shows this entity to a player: nobody listens to what is in it, or only those who are known to do nothing with it.
     * Then all players can get the same, also between the ticks, when a {@link PairingRound} is not possible.
     */
    public boolean isQuiet(final Packet<?> packet, @Nullable final net.minecraft.world.entity.Entity about) {
        return this.isQuiet(packet, about, 0);
    }

    /** @param players how many get it now, for the report */
    private boolean isQuiet(final Packet<?> packet, @Nullable final net.minecraft.world.entity.Entity about, final int players) {
        if (about == null || !(packet instanceof final ClientboundBundlePacket bundle) || this.quiet == null || !QUIET_BUNDLES.on() || !ProtocolLib.SWITCH.on() || !PairingRound.SWITCH.on()
            || this.library.calls.hasOutboundListener(this.manager, this.library.bundleType)) {
            return false;
        }
        boolean any = false;
        for (final Packet<?> part : bundle.subPackets()) {
            final Object type = this.library.type(part.getClass());
            if (type == ProtocolLib.UNKNOWN_TYPE || this.library.whoListens(this.manager, type) != ProtocolLib.NOBODY && !this.quiet.nothingToDo(type, weft.compat.quiet.QuietPackets.entityId(part), about, players)) {
                return false;
            }
            any = true;
        }
        // ProtocolLib throws an empty one away
        return any && !this.library.calls.hasAsyncListener(this.manager, this.library.bundleType, bundle);
    }
    // Weft end - quiet

    /**
     * Whether these players can be told with one object that an entity comes into their sight: nobody looks into it, or a
     * {@link PairingRound} gives each of them what his listeners make of it. Otherwise everyone needs packets of his own as on Paper,
     * for a listener may write something into the object that is meant for one player only.
     *
     * @param about the entity
     * @param later whether it will be sent by the server thread within the tick
     */
    public boolean shares(final ClientboundBundlePacket bundle, final net.minecraft.world.entity.Entity about, final Audience audience, final boolean ticking, final boolean later) {
        long watched = 0L;
        for (int i = 0; i < audience.words(); ++i) {
            watched |= audience.word(i) & this.bits[i];
        }
        if (watched == 0L) {
            return true;
        }
        if (this.manager == null || !ProtocolLib.SWITCH.on() || !PairingRound.SWITCH.on()) {
            return false;
        }
        return this.library.whoListens(this.manager, bundle) == ProtocolLib.NOBODY || this.isQuiet(bundle, about)
            || ticking && (later || Here.onServerThread() && !Team.isRunning()) && PairingRound.takes(this.library, this.manager, bundle);
    }

    /**
     * A packet is sent to these players.
     *
     * @param about the entity that it is about, if the caller knows
     * @return who still has to get it
     */
    public Audience pass(final Tape tape, final Roster roster, final Packet<?> packet, final Audience audience, final boolean ticking, @Nullable final net.minecraft.world.entity.Entity about) { // Weft - quiet
        final boolean bundle = packet instanceof ClientboundBundlePacket;
        final Object type = this.library.type(packet.getClass());
        final int listeners = bundle && this.manager != null && ProtocolLib.SWITCH.on() && PairingRound.SWITCH.on()
            ? this.library.whoListens(this.manager, (ClientboundBundlePacket) packet) : this.whoListens(type);
        final int move = listeners == ProtocolLib.NOBODY ? -1 : Move.kind(packet); // Weft - quiet
        if (listeners == ProtocolLib.NOBODY || this.isQuiet(type, move >= 0 ? Move.entityId(move, packet) : weft.compat.quiet.QuietPackets.entityId(packet), about, audience)
            || bundle && this.isQuiet(packet, about, audience.size())) { // Weft - quiet
            if (Weft.VERIFY) {
                this.verifyNobody(packet, audience);
            }
            return audience;
        }
        final long[] others = new long[audience.words()];
        boolean any = false;
        for (int i = 0; i < others.length; ++i) {
            others[i] = audience.word(i) & ~this.bits[i];
            any |= others[i] != audience.word(i);
        }
        if (!any) {
            return audience;
        }
        // Listeners run on the server thread only, and not while a team runs. The others put the packet down for each of these players, see PluginChannels.
        final boolean here = Here.onServerThread() && !Team.isRunning();
        final int kind = here && listeners == ProtocolLib.ANY_THREAD && ticking && LISTENERS.on() && tape.knowsFormat() ? move : -1; // Weft - quiet
        final Round round = kind >= 0 ? new Round(tape, roster, this, packet, type, new Move(kind)) : here && ticking && this.manager != null && ProtocolLib.SWITCH.on()
            ? bundle ? PairingRound.of(tape, roster, this, this.manager, (ClientboundBundlePacket) packet, about, audience)
                : SHOWN.on() && Values.knows(packet.getClass()) ? new Round(tape, roster, this, packet, type, new Values()) : null : null;
        if (round != null) {
            if (this.quiet != null) this.quiet.called(type, audience.size() - Audience.of(others).size()); // Weft - quiet: the others are counted at the door
            PluginChannels.asks(audience.size());
            round.run(audience, this.bits);
        } else {
            for (int i = 0; i < others.length; ++i) {
                for (long word = audience.word(i) & this.bits[i]; word != 0L; word &= word - 1L) {
                    this.players[(i << 6) + Long.numberOfTrailingZeros(word)].send(packet);
                }
            }
        }
        return Audience.of(others);
    }

    /** Verify mode: whether ProtocolLib agrees for every one of these players. */
    public void verifyNobody(final Packet<?> packet, final Audience audience) {
        // Weft start - quiet
        final java.util.List<String> names = this.quiet == null ? java.util.List.of() : this.quiet.names(this.library.type(packet.getClass()));
        if (!names.isEmpty()) { // ProtocolLib calls them, and the packet has to be the same afterwards
            if (!Here.onServerThread() || Team.isRunning()) return; // their code runs on the server thread only
            Object before = null;
            for (int i = 0; i < audience.words(); ++i) {
                for (long word = audience.word(i) & this.bits[i]; word != 0L; word &= word - 1L) {
                    final int number = (i << 6) + Long.numberOfTrailingZeros(word);
                    final net.minecraft.network.Connection connection = ((net.minecraft.server.network.ServerGamePacketListenerImpl) this.players[number]).connection;
                    if (before == null) before = Injection.bytes(connection, packet);
                    this.injections[number].verifyQuiet(connection, packet, before, names);
                }
            }
            return;
        }
        // ProtocolLib calls those who listen to the parts of a bundle
        final java.util.List<Object> before = packet instanceof final ClientboundBundlePacket bundle && Here.onServerThread() && !Team.isRunning() ? this.bytes(bundle, audience) : null;
        // Weft end - quiet
        for (int i = 0; i < audience.words(); ++i) {
            for (long word = audience.word(i) & this.bits[i]; word != 0L; word &= word - 1L) {
                this.injections[(i << 6) + Long.numberOfTrailingZeros(word)].verifyNobody(packet);
            }
        }
        // Weft start - quiet
        if (before != null) {
            weft.Verify.check("quiet.bundles", before.equals(this.bytes((ClientboundBundlePacket) packet, audience)), () -> "a listener that should do nothing has changed " + packet);
        }
    }

    /** The bytes of each part, or null if ProtocolLib watches none of them. */
    @Nullable
    private java.util.List<Object> bytes(final ClientboundBundlePacket bundle, final Audience audience) {
        for (int i = 0; i < audience.words(); ++i) {
            final long word = audience.word(i) & this.bits[i];
            if (word != 0L) {
                final net.minecraft.network.Connection connection = ((net.minecraft.server.network.ServerGamePacketListenerImpl) this.players[(i << 6) + Long.numberOfTrailingZeros(word)]).connection;
                final java.util.List<Object> bytes = new java.util.ArrayList<>();
                bundle.subPackets().forEach(part -> bytes.add(Injection.bytes(connection, part)));
                return bytes;
            }
        }
        return null;
    }
    // Weft end - quiet
}
