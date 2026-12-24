package weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.player;

import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.ConnectionState;

public class User {

    public native ConnectionState getPostViaEncoderState();

    public native ConnectionState getPreViaEncoderState();

    public native ClientVersion getClientVersion();
}
