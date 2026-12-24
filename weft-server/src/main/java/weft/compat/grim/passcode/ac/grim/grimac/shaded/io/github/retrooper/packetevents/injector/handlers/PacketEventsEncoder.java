package weft.compat.grim.passcode.ac.grim.grimac.shaded.io.github.retrooper.packetevents.injector.handlers;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import org.bukkit.entity.Player;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.compat.grim.PassCheck;
import weft.compat.grim.PassPart;
import weft.net.PacketWatcher;
import weft.net.Pass;
import weft.compat.grim.passcode.ac.grim.grimac.GrimAPI;
import weft.compat.grim.passcode.ac.grim.grimac.player.GrimPlayer;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.PacketEvents;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.PacketEventsAPI;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event.PacketSendEvent;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.ConnectionState;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.player.User;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.io.github.retrooper.packetevents.util.viaversion.ViaVersionUtil;

public class PacketEventsEncoder extends ChannelOutboundHandlerAdapter implements PacketWatcher {

    public User user;
    public Player player;
    public boolean handleCompression;
    public boolean handledCompression;
    private boolean hold;
    private boolean preVia;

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
