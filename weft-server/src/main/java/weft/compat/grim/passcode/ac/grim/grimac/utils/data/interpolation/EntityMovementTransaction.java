package weft.compat.grim.passcode.ac.grim.grimac.utils.data.interpolation;

import weft.compat.grim.passcode.ac.grim.grimac.player.GrimPlayer;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.vector.positionpath.PositionPath;

public final class EntityMovementTransaction implements Runnable {

    public EntityMovementTransaction(final GrimPlayer player, final int entity, final PositionPath path, final Float yaw, final Float pitch, final boolean relative,
        final boolean hasPlace, final double x, final double y, final double z, final boolean sync, final int transaction) {
    }

    @Override
    public native void run();
}
