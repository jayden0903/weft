package weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.packettype;

import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.ConnectionState;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.PacketSide;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.player.ClientVersion;

public final class PacketType {

    public static native PacketTypeCommon getById(PacketSide side, ConnectionState state, ClientVersion version, int number);

    public static class Play {

        public enum Client implements PacketTypeCommon {
        }

        public enum Server implements PacketTypeCommon {
        }
    }
}
