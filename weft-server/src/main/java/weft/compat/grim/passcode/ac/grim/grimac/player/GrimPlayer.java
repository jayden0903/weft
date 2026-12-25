package weft.compat.grim.passcode.ac.grim.grimac.player;

import java.util.concurrent.atomic.AtomicInteger;
import weft.compat.grim.passcode.ac.grim.grimac.manager.CheckManager;
import weft.compat.grim.passcode.ac.grim.grimac.utils.latency.CompensatedEntities;
import weft.compat.grim.passcode.ac.grim.grimac.utils.latency.LatencyUtils;

public class GrimPlayer {

    public int entityID;
    public final AtomicInteger lastTransactionSent = null;
    public final CompensatedEntities compensatedEntities = null;
    public final LatencyUtils latencyUtils = null;
    public final CheckManager checkManager = null;

    public native void sendTransaction();
}
