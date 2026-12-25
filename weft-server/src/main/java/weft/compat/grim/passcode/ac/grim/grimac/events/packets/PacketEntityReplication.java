package weft.compat.grim.passcode.ac.grim.grimac.events.packets;

import java.util.concurrent.atomic.AtomicBoolean;
import weft.compat.ClassTemplate.Add;
import weft.compat.grim.Loops;
import weft.compat.grim.Moves;
import weft.compat.grim.passcode.ac.grim.grimac.checks.GrimProcessor;
import weft.compat.grim.passcode.ac.grim.grimac.checks.type.PacketSendListener;
import weft.compat.grim.passcode.ac.grim.grimac.player.GrimPlayer;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event.PacketSendEvent;
import weft.compat.grim.passcode.ac.grim.grimac.utils.data.TrackerData;
import weft.compat.grim.passcode.ac.grim.grimac.utils.data.interpolation.EntityMovementTransaction;
import weft.compat.grim.passcode.ac.grim.grimac.utils.latency.CompensatedEntities;
import weft.net.PacketWatcher;

public class PacketEntityReplication extends GrimProcessor implements PacketSendListener {

    private final AtomicBoolean hasSentPreWavePacket = null;

    @Override
    public native void onPacketSend(PacketSendEvent event);

    /** The move of an entity from the bytes of its packet, for a client of the server's own version. {@link PacketWatcher#weft$do} says what comes back. */
    @Add
    public int weft$move(final int kind, final byte[] bytes, final int from, final int to) {
        final int at = Moves.content(kind, bytes, from, to);
        if (at < 0) {
            return PacketWatcher.CANNOT;
        }
        final GrimPlayer player = this.player;
        final int entity = Moves.entity(bytes, from);
        final TrackerData data = player.compensatedEntities.getTrackedEntity(entity);
        if (data == null) {
            return PacketWatcher.DONE;
        }
        int did = PacketWatcher.DONE;
        if (!this.hasSentPreWavePacket.get() && this.hasSentPreWavePacket.compareAndSet(false, true)) {
            player.sendTransaction();
            did = PacketWatcher.WROTE;
        }
        final boolean relative = kind != Moves.SYNC;
        final boolean hasPlace = kind != Moves.ROTATION;
        double x = 0.0, y = 0.0, z = 0.0;
        if (relative) {
            if (hasPlace) {
                x = Moves.step(bytes, at);
                y = Moves.step(bytes, at + 2);
                z = Moves.step(bytes, at + 4);
            }
            data.setX(data.getX() + x);
            data.setY(data.getY() + y);
            data.setZ(data.getZ() + z);
        } else {
            data.setX(x = Moves.place(bytes, at));
            data.setY(y = Moves.place(bytes, at + 8));
            data.setZ(z = Moves.place(bytes, at + 16));
        }
        final Float yaw = Moves.yaw(kind, bytes, at), pitch = Moves.pitch(kind, bytes, at);
        if (yaw != null) {
            data.setXRot(yaw);
            data.setYRot(pitch);
        }
        if (data.getLastTransactionHung() == player.lastTransactionSent.get()) {
            player.sendTransaction();
            did = PacketWatcher.WROTE;
        }
        final int transaction = player.lastTransactionSent.get();
        data.setLastTransactionHung(transaction);
        final EntityMovementTransaction task = new EntityMovementTransaction(player, entity, null, yaw, pitch, relative, hasPlace, x, y, z, !relative, transaction);
        player.latencyUtils.addRealTimeTask(transaction, task);
        player.latencyUtils.addRealTimeTask(transaction + 1, task);
        return did;
    }

    /** Looks at what is known about these entities, see {@link Loops#seen}. */
    @Add
    public void weft$ahead(final int[] entities, final int count) {
        final CompensatedEntities all = this.player.compensatedEntities;
        int seen = 0;
        for (int i = 0; i < count; ++i) {
            final TrackerData data = all.getTrackedEntity(entities[i]);
            seen += data == null ? 0 : data.getLastTransactionHung();
        }
        Loops.seen = seen;
    }

    /**
     * Verify mode: what is known about this entity afterwards, if nothing more is sent or as many transactions as there have to be. Null if the packet cannot be read.
     *
     * @param starts the tick may begin on its own thread just now, and then the first packet of it has a transaction in front
     */
    @Add
    public String weft$expects(final int kind, final byte[] bytes, final int from, final int to, final boolean sends, final boolean starts) {
        final int at = Moves.content(kind, bytes, from, to);
        if (at < 0) {
            return null;
        }
        final TrackerData data = this.player.compensatedEntities.getTrackedEntity(Moves.entity(bytes, from));
        int transaction = this.player.lastTransactionSent.get();
        if (data == null) {
            return "none " + transaction;
        }
        if (sends && (starts || !this.hasSentPreWavePacket.get())) {
            ++transaction;
        }
        if (sends && data.getLastTransactionHung() == transaction) {
            ++transaction;
        }
        final boolean relative = kind != Moves.SYNC;
        final boolean moves = kind != Moves.ROTATION;
        final Float yaw = Moves.yaw(kind, bytes, at), pitch = Moves.pitch(kind, bytes, at);
        return Moves.state(
            relative ? data.getX() + (moves ? Moves.step(bytes, at) : 0.0) : Moves.place(bytes, at),
            relative ? data.getY() + (moves ? Moves.step(bytes, at + 2) : 0.0) : Moves.place(bytes, at + 8),
            relative ? data.getZ() + (moves ? Moves.step(bytes, at + 4) : 0.0) : Moves.place(bytes, at + 16),
            yaw == null ? data.getXRot() : yaw, pitch == null ? data.getYRot() : pitch, transaction, transaction);
    }

    @Add
    public String weft$knows(final int entity) {
        final TrackerData data = this.player.compensatedEntities.getTrackedEntity(entity);
        final int transaction = this.player.lastTransactionSent.get();
        return data == null ? "none " + transaction
            : Moves.state(data.getX(), data.getY(), data.getZ(), data.getXRot(), data.getYRot(), data.getLastTransactionHung(), transaction);
    }
}
