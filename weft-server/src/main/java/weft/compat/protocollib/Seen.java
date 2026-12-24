package weft.compat.protocollib;

import net.minecraft.network.protocol.Packet;
import weft.net.Audience;
import weft.net.Roster;
import weft.net.Tape;

/** What a packet was at one moment. Its listeners get the packet itself and may change it. */
interface Seen {

    void read(Packet<?> packet);

    /** Whether the encoder would write the same. */
    boolean sameAs(Packet<?> packet);

    /** Writes that for these players. */
    void write(Tape tape, Roster roster, Audience audience);
}
