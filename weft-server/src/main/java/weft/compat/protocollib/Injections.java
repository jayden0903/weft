package weft.compat.protocollib;

import javax.annotation.Nullable;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ServerPlayerConnection;
import weft.Switch;
import weft.Weft;
import weft.area.Here;
import weft.net.Audience;
import weft.net.Roster;
import weft.net.Tape;
import weft.team.Team;

/** Those players of a {@link Roster} whose connections ProtocolLib watches. */
public final class Injections {

    static final Switch LISTENERS = Switch.of("protocollib.listeners", true);

    final ServerPlayerConnection[] players;
    final Injection[] injections; // by number, null for the others
    private final long[] bits;
    /** Null if there are several, for example while ProtocolLib is reloaded. */
    @Nullable
    private final Object manager;
    final ProtocolLib library;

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

    /** Whether ProtocolLib has nothing to do with this kind of packet, one of the constants in {@link Tape}. */
    public boolean ignores(final int kind) {
        return this.whoListens(this.library.type(Move.CLASSES[kind])) == ProtocolLib.NOBODY;
    }

    /**
     * A packet is sent to these players.
     *
     * @return who still has to get it
     */
    public Audience pass(final Tape tape, final Roster roster, final Packet<?> packet, final Audience audience, final boolean ticking) {
        final Object type = this.library.type(packet.getClass());
        final int listeners = this.whoListens(type);
        if (listeners == ProtocolLib.NOBODY) {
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
        final int kind = here && listeners == ProtocolLib.ANY_THREAD && ticking && LISTENERS.on() && tape.knowsFormat() ? Move.kind(packet) : -1;
        if (kind >= 0) {
            new Round(tape, roster, this, packet, type, kind).run(audience, this.bits);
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
        for (int i = 0; i < audience.words(); ++i) {
            for (long word = audience.word(i) & this.bits[i]; word != 0L; word &= word - 1L) {
                this.injections[(i << 6) + Long.numberOfTrailingZeros(word)].verifyNobody(packet);
            }
        }
    }
}
