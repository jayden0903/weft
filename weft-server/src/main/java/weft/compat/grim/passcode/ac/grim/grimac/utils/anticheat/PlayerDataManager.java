package weft.compat.grim.passcode.ac.grim.grimac.utils.anticheat;

import weft.compat.grim.passcode.ac.grim.grimac.player.GrimPlayer;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.player.User;

public class PlayerDataManager {

    public native GrimPlayer getPlayer(User user);
}
