package weft.compat.grim.passcode.ac.grim.grimac.manager;

import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.grim.Listeners;
import weft.compat.grim.PassCheck;
import weft.compat.grim.PassPart;
import weft.compat.grim.passcode.ac.grim.grimac.checks.type.PacketSendListener;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event.PacketSendEvent;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event.simple.PacketPlaySendEvent;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.packettype.PacketType;

public class CheckManager {

    /** By the type of the packet, made when the first one comes. On the event loop of the player. */
    @Add
    private PacketSendListener[][] weft$known;

    /** Those checks of this player that act on this packet. The others are not called. */
    @Add
    private PacketSendListener[] weft$acting(final PacketSendListener[] all, final PacketSendEvent event) {
        if (event.getClass() != PacketPlaySendEvent.class || !PassPart.SWITCH.on()) {
            return all;
        }
        final PacketType.Play.Server type = (PacketType.Play.Server) event.getPacketType();
        PacketSendListener[][] known = this.weft$known;
        if (known == null) {
            this.weft$known = known = new PacketSendListener[PacketType.Play.Server.values().length][];
        }
        PacketSendListener[] acting = known[type.ordinal()];
        if (acting == null) {
            known[type.ordinal()] = acting = (PacketSendListener[]) Listeners.checks(all, type.name());
        }
        if (Weft.VERIFY) {
            this.weft$prove(all, acting, event);
        }
        return acting;
    }

    /** Verify mode: calls all that are left out. */
    @Add
    private void weft$prove(final PacketSendListener[] all, final PacketSendListener[] acting, final PacketSendEvent sent) {
        int next = 0;
        for (final PacketSendListener check : all) {
            if (next < acting.length && acting[next] == check) {
                ++next;
            } else {
                final long before = PassCheck.state(sent.getByteBuf(), sent.isCancelled(), sent.needsReEncode(), sent.getLastUsedWrapper(), sent.hasPostTasks(), sent.hasTasksAfterSend());
                check.onPacketSend(sent);
                final long after = PassCheck.state(sent.getByteBuf(), sent.isCancelled(), sent.needsReEncode(), sent.getLastUsedWrapper(), sent.hasPostTasks(), sent.hasTasksAfterSend());
                PassCheck.same("grim.checks", check, sent.getPacketType(), before, after);
            }
        }
    }
}
