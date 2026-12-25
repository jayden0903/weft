package weft.compat.grim.passcode.ac.grim.grimac.manager;

import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.grim.Listeners;
import weft.compat.grim.PassCheck;
import weft.compat.grim.PassPart;
import weft.compat.grim.Receivers;
import weft.compat.grim.passcode.ac.grim.grimac.checks.type.PacketReceiveListener;
import weft.compat.grim.passcode.ac.grim.grimac.checks.type.PacketSendListener;
import weft.compat.grim.passcode.ac.grim.grimac.checks.type.PreViaPacketReceiveListener;
import weft.compat.grim.passcode.ac.grim.grimac.events.packets.PacketEntityReplication;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event.PacketReceiveEvent;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event.PacketSendEvent;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event.simple.PacketPlayReceiveEvent;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event.simple.PacketPlaySendEvent;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.ConnectionState;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.packettype.PacketType;

public class CheckManager {

    private final PacketSendListener[] packetSendListeners = null;

    /** The only check that wants to know where entities go. */
    @Add
    private PacketEntityReplication weft$entities;

    @Add
    public PacketEntityReplication weft$entities() {
        PacketEntityReplication found = this.weft$entities;
        if (found == null) {
            for (final PacketSendListener check : this.packetSendListeners) {
                if (check.getClass() == PacketEntityReplication.class) {
                    this.weft$entities = found = (PacketEntityReplication) check;
                }
            }
        }
        return found;
    }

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

    /** The same for what the client sends. */
    @Add
    private PacketReceiveListener[][] weft$receivers;
    @Add
    private PreViaPacketReceiveListener[][] weft$earlyReceivers;

    @Add
    private PacketReceiveListener[] weft$acting(final PacketReceiveListener[] all, final PacketReceiveEvent event) {
        if (event.getClass() != PacketPlayReceiveEvent.class || event.getConnectionState() != ConnectionState.PLAY || !Receivers.SWITCH.on()) {
            return all;
        }
        final PacketType.Play.Client type = (PacketType.Play.Client) event.getPacketType();
        PacketReceiveListener[][] known = this.weft$receivers;
        if (known == null) {
            this.weft$receivers = known = new PacketReceiveListener[PacketType.Play.Client.values().length][];
        }
        PacketReceiveListener[] acting = known[type.ordinal()];
        if (acting == null) {
            known[type.ordinal()] = acting = (PacketReceiveListener[]) Receivers.acting(all, Receivers.CHECK, type.name());
        }
        if (Weft.VERIFY) {
            int next = 0;
            for (final PacketReceiveListener check : all) {
                if (next < acting.length && acting[next] == check) {
                    ++next;
                } else {
                    final long before = weft$state(event);
                    check.onPacketReceive(event);
                    PassCheck.same("grim.receivers", check, type, before, weft$state(event));
                }
            }
        }
        return acting;
    }

    @Add
    private PreViaPacketReceiveListener[] weft$acting(final PreViaPacketReceiveListener[] all, final PacketReceiveEvent event) {
        if (event.getClass() != PacketPlayReceiveEvent.class || event.getConnectionState() != ConnectionState.PLAY || !Receivers.SWITCH.on()) {
            return all;
        }
        final PacketType.Play.Client type = (PacketType.Play.Client) event.getPacketType();
        PreViaPacketReceiveListener[][] known = this.weft$earlyReceivers;
        if (known == null) {
            this.weft$earlyReceivers = known = new PreViaPacketReceiveListener[PacketType.Play.Client.values().length][];
        }
        PreViaPacketReceiveListener[] acting = known[type.ordinal()];
        if (acting == null) {
            known[type.ordinal()] = acting = (PreViaPacketReceiveListener[]) Receivers.acting(all, Receivers.EARLY_CHECK, type.name());
        }
        if (Weft.VERIFY) {
            int next = 0;
            for (final PreViaPacketReceiveListener check : all) {
                if (next < acting.length && acting[next] == check) {
                    ++next;
                } else {
                    final long before = weft$state(event);
                    check.onPreViaPacketReceive(event);
                    PassCheck.same("grim.receivers", check, type, before, weft$state(event));
                }
            }
        }
        return acting;
    }

    @Add
    private static long weft$state(final PacketReceiveEvent event) {
        return PassCheck.state(event.getByteBuf(), event.isCancelled(), event.needsReEncode(), event.getLastUsedWrapper(), event.hasPostTasks(), false);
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
