package weft.compat.grim.passcode.ac.grim.grimac.shaded.io.github.retrooper.packetevents.injector.handlers;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import org.bukkit.entity.Player;
import weft.Verify;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.compat.grim.Loops;
import weft.compat.grim.Moves;
import weft.compat.grim.PassCheck;
import weft.compat.grim.PassPart;
import weft.net.PacketPromise;
import weft.net.PacketWatcher;
import weft.net.Pass;
import weft.compat.grim.passcode.ac.grim.grimac.GrimAPI;
import weft.compat.grim.passcode.ac.grim.grimac.events.packets.PacketEntityReplication;
import weft.compat.grim.passcode.ac.grim.grimac.player.GrimPlayer;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.PacketEvents;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.PacketEventsAPI;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event.EventManager;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event.PacketSendEvent;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.ConnectionState;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.player.ClientVersion;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.player.User;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.io.github.retrooper.packetevents.util.viaversion.ViaVersionUtil;

public class PacketEventsEncoder extends ChannelOutboundHandlerAdapter implements PacketWatcher {

    public User user;
    public Player player;
    public boolean handleCompression;
    public boolean handledCompression;
    private boolean hold;
    private boolean preVia;
    private ChannelPromise promise;

    private native PacketSendEvent handleClientBoundPacket(Channel channel, User user, Object player, ByteBuf buffer, ChannelPromise promise, boolean preVia) throws Exception;

    private native void weft$write(ChannelHandlerContext context, Object message, ChannelPromise promise) throws Exception;

    /** A packet that nobody here acts on is handed on without an event. */
    @Replace
    public void write(final ChannelHandlerContext context, final Object message, final ChannelPromise promise) throws Exception {
        if (message instanceof final ByteBuf bytes && Pass.ignores(this, bytes)) {
            if (Weft.VERIFY) {
                Pass.prove(context, this, bytes);
            }
            context.write(message, promise);
        } else if (promise instanceof final PacketPromise own) {
            own.expectBookkeeping(true); // it notes the last promise, and takes the note back when that is done; what it does after sending is a listener of its own
            try {
                this.weft$write(context, message, promise);
            } finally {
                own.expectBookkeeping(false);
            }
        } else {
            this.weft$write(context, message, promise);
        }
    }

    @Add
    public int weft$look(final int packet) {
        final PacketEventsAPI<?> api = PacketEvents.getAPI();
        final User user = this.user;
        if (this.hold || user == null || this.handleCompression && !this.handledCompression || api == null || !PassPart.SWITCH.on() || api.getSettings().reEncodeByDefault()) {
            return ACTS;
        }
        final boolean late = !this.preVia;
        final boolean early = this.preVia || api.getSettings().isPreViaInjection() && !ViaVersionUtil.isAvailable();
        if (late && user.getPostViaEncoderState() != ConnectionState.PLAY || early && user.getPreViaEncoderState() != ConnectionState.PLAY) {
            return ACTS;
        }
        return api.getEventManager().weft$look(packet, late, early, user.getClientVersion());
    }

    /** The player himself, or what he rides as far as GrimAC knows. */
    @Add
    public boolean weft$isHis(final int entity) {
        final GrimPlayer player = GrimAPI.INSTANCE.getPlayerDataManager().getPlayer(this.user);
        if (player == null || player.entityID == entity) {
            return true;
        }
        final Integer vehicle = player.compensatedEntities.serverPlayerVehicle;
        return vehicle != null && vehicle.intValue() == entity;
    }

    @Add
    public void weft$missed() {
    }

    /** The packets that only say where an entity goes, without an event. */
    @Add
    public int weft$do(final ChannelHandlerContext context, final int packet, final byte[] bytes, final int from, final int to) {
        final int kind = PacketEvents.getAPI().getEventManager().weft$move(packet, this.user.getClientVersion());
        if (kind < 0) {
            return CANNOT;
        }
        final GrimPlayer player = GrimAPI.INSTANCE.getPlayerDataManager().getPlayer(this.user);
        if (player == null) {
            return DONE;
        }
        final PacketEntityReplication entities = player.checkManager.weft$entities();
        if (entities == null) {
            return CANNOT;
        }
        if (Weft.VERIFY) {
            return this.weft$proveMove(context, entities, kind, bytes, from, to);
        }
        try {
            return entities.weft$move(kind, bytes, from, to);
        } catch (final Exception e) {
            PacketEvents.getAPI().getLogManager().warn("PacketEvents caught an unhandled exception while calling your listener.", e);
            return WROTE;
        }
    }

    /** Of the moves among these packets. */
    @Add
    public void weft$ahead(final int[] packets, final int[] entities, final int count) {
        final PacketEventsAPI<?> api = PacketEvents.getAPI();
        final User user = this.user;
        if (api == null || user == null || !Loops.AHEAD.on()) {
            return;
        }
        final GrimPlayer player = GrimAPI.INSTANCE.getPlayerDataManager().getPlayer(user);
        final PacketEntityReplication replication = player == null ? null : player.checkManager.weft$entities();
        if (replication == null) {
            return;
        }
        final EventManager events = api.getEventManager();
        final ClientVersion client = user.getClientVersion();
        int moves = 0;
        for (int i = 0; i < count; ++i) {
            if (packets[i] < 256 && events.weft$move(packets[i], client) >= 0) {
                entities[moves++] = entities[i];
            }
        }
        if (moves >= Loops.FEW) {
            replication.weft$ahead(entities, moves);
        }
    }

    /** What {@code write} does with a packet before it hands it on: the same calls, without the listener that takes the promise away again. */
    @Add
    public int weft$give(final ChannelHandlerContext context, final ByteBuf packet, final ChannelPromise promise) throws Exception {
        final ChannelPromise before = this.promise;
        this.promise = promise;
        try {
            boolean same = weft$leaves(this.handleClientBoundPacket(context.channel(), this.user, this.player, packet, this.promise, this.preVia));
            if (!this.preVia && PacketEvents.getAPI().getSettings().isPreViaInjection() && !ViaVersionUtil.isAvailable()) {
                same &= weft$leaves(this.handleClientBoundPacket(context.channel(), this.user, this.player, packet, this.promise, true));
            }
            return same ? WROTE : CHANGED;
        } finally {
            if (this.promise == promise) { // not if a listener has written a packet meanwhile
                this.promise = before;
            }
        }
    }

    @Add
    private static boolean weft$leaves(final PacketSendEvent event) {
        return event != null && PassCheck.leaves(event.isCancelled(), event.getLastUsedWrapper());
    }

    /** Verify mode: GrimAC does it itself, and knows afterwards what {@link PacketEntityReplication#weft$move} would have come to. */
    @Add
    private int weft$proveMove(final ChannelHandlerContext context, final PacketEntityReplication entities, final int kind, final byte[] bytes, final int from, final int to) {
        final String sending = entities.weft$expects(kind, bytes, from, to, true, false), silent = entities.weft$expects(kind, bytes, from, to, false, false);
        final String starting = entities.weft$expects(kind, bytes, from, to, true, true);
        if (sending == null) {
            return CANNOT;
        }
        final ByteBuf copy = Unpooled.copiedBuffer(bytes, from, to - from);
        String did = this.weft$prove(context, copy, this.preVia);
        if (did == null && !this.preVia && PacketEvents.getAPI().getSettings().isPreViaInjection() && !ViaVersionUtil.isAvailable()) {
            did = this.weft$prove(context, copy, true);
        }
        final boolean same = copy.equals(Unpooled.wrappedBuffer(bytes, from, to - from));
        copy.release();
        final String result = did != null ? did : same ? entities.weft$knows(Moves.entity(bytes, from)) : "other bytes";
        Verify.check("grim.moves", result.equals(sending) || result.equals(silent) || result.equals(starting), () -> "kind " + kind + ": " + result + " and not " + sending);
        return WROTE;
    }

    /** Verify mode. */
    @Add
    public String weft$prove(final ChannelHandlerContext context, final ByteBuf copy) {
        final GrimPlayer player = GrimAPI.INSTANCE.getPlayerDataManager().getPlayer(this.user);
        final int before = player == null ? 0 : player.lastTransactionSent.get();
        String did = this.weft$prove(context, copy, this.preVia);
        if (did == null && !this.preVia && PacketEvents.getAPI().getSettings().isPreViaInjection() && !ViaVersionUtil.isAvailable()) {
            did = this.weft$prove(context, copy, true);
        }
        return did != null || player == null || player.lastTransactionSent.get() == before ? did : "a transaction";
    }

    @Add
    private String weft$prove(final ChannelHandlerContext context, final ByteBuf copy, final boolean early) {
        try {
            final PacketSendEvent event = this.handleClientBoundPacket(context.channel(), this.user, this.player, copy, context.newPromise(), early);
            return event == null ? "no event" : PassCheck.did(event.isCancelled(), event.needsReEncode(), event.getLastUsedWrapper(), event.hasPostTasks(), event.hasTasksAfterSend());
        } catch (final Exception e) {
            return e.toString();
        }
    }
}
