package weft.net;

import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;

/** What the entity tracker last saw of a player, see {@link ViewTracker}. One per {@code ServerPlayer}, main thread only. */
public final class ViewerState {

    ViewTracker owner;
    int scan;
    double x;
    double z;
    Object chunkLoader;
    int sendDistance;
    boolean spectator;
    Entity camera;
    ServerGamePacketListenerImpl connection;
    int hiddenVersion;
    /** Where {@link #number} is valid. Null while the player is in no level. */
    ViewTracker numbering;
    int number;
}
