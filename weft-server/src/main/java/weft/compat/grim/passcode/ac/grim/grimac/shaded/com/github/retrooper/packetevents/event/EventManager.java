package weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event;

import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.grim.Listeners;
import weft.compat.grim.PassCheck;
import weft.compat.grim.PassPart;
import weft.compat.grim.Receivers;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.PacketEvents;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event.simple.PacketPlayReceiveEvent;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event.simple.PacketPlaySendEvent;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.ConnectionState;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.PacketSide;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.packettype.PacketType;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import weft.compat.grim.passcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.player.ClientVersion;

public class EventManager {

    private volatile PacketListenerCommon[] listeners;

    /** Who acts on what, of the listeners at one time. */
    @Add
    private volatile Listeners weft$known;

    /** Those listeners of one pass that act on this packet. The others are not called. */
    @Add
    private PacketListenerCommon[] weft$acting(final PacketListenerCommon[] all, final PacketEvent event, final boolean early) {
        if (event.getClass() == PacketPlayReceiveEvent.class && Receivers.SWITCH.on()) {
            return this.weft$receiving(all, (PacketPlayReceiveEvent) event, early);
        }
        if (event.getClass() != PacketPlaySendEvent.class || !PassPart.SWITCH.on()) {
            return all;
        }
        final Listeners known = this.weft$known(all);
        if (!known.isComplete()) {
            return all;
        }
        final PacketPlaySendEvent sent = (PacketPlaySendEvent) event;
        final PacketListenerCommon[] acting = (PacketListenerCommon[]) known.acting(((PacketType.Play.Server) sent.getPacketType()).ordinal(), early);
        if (Weft.VERIFY) {
            this.weft$prove(all, acting, sent, early);
        }
        return acting;
    }

    /** The first is the list it was made for, the others are by the type of the packet. */
    @Add
    private volatile PacketListenerCommon[][] weft$receivers;

    /** Those listeners that act on what a client has sent, whether they see it as he has sent it or not. */
    @Add
    private PacketListenerCommon[] weft$receiving(final PacketListenerCommon[] all, final PacketPlayReceiveEvent event, final boolean early) {
        if (event.getConnectionState() != ConnectionState.PLAY) {
            return all;
        }
        PacketListenerCommon[][] known = this.weft$receivers;
        if (known == null || known[0] != all) {
            final PacketType.Play.Client[] types = PacketType.Play.Client.values();
            known = new PacketListenerCommon[types.length + 1][];
            known[0] = all;
            for (final PacketType.Play.Client type : types) {
                known[type.ordinal() + 1] = (PacketListenerCommon[]) Receivers.acting(all, Receivers.LISTENER, type.name());
            }
            this.weft$receivers = known;
        }
        final PacketListenerCommon[] acting = known[((PacketType.Play.Client) event.getPacketType()).ordinal() + 1];
        if (Weft.VERIFY) {
            int next = 0;
            for (final PacketListenerCommon listener : all) {
                if (next < acting.length && acting[next] == listener) {
                    ++next;
                } else if (listener.isPreVia() == early) {
                    final long before = PassCheck.state(event.getByteBuf(), event.isCancelled(), event.needsReEncode(), event.getLastUsedWrapper(), event.hasPostTasks(), false);
                    event.call(listener);
                    final long after = PassCheck.state(event.getByteBuf(), event.isCancelled(), event.needsReEncode(), event.getLastUsedWrapper(), event.hasPostTasks(), false);
                    PassCheck.same("grim.receivers", listener, event.getPacketType(), before, after);
                }
            }
        }
        return acting;
    }

    @Add
    private Listeners weft$known(final PacketListenerCommon[] all) {
        final Listeners known = this.weft$known;
        return known != null && known.isFor(all) ? known : this.weft$look(all);
    }

    @Add
    private Listeners weft$look(final PacketListenerCommon[] all) {
        final boolean[] early = new boolean[all.length];
        for (int i = 0; i < early.length; ++i) {
            early[i] = all[i].isPreVia();
        }
        final PacketType.Play.Server[] types = PacketType.Play.Server.values();
        final String[] names = new String[types.length];
        for (int i = 0; i < names.length; ++i) {
            names[i] = types[i].name();
        }
        final ClientVersion version = PacketEvents.getAPI().getServerManager().getVersion().toClientVersion();
        final int[] numbers = new int[256];
        for (int i = 0; i < numbers.length; ++i) {
            final PacketTypeCommon type = PacketType.getById(PacketSide.SERVER, ConnectionState.PLAY, version, i);
            numbers[i] = type == null ? -1 : ((PacketType.Play.Server) type).ordinal();
        }
        final Listeners known = new Listeners(all, early, names, numbers, version);
        this.weft$known = known;
        return known;
    }

    /** Whether any listener would do something with a packet, see {@link weft.net.PacketWatcher#weft$look}. */
    @Add
    public int weft$look(final int packet, final boolean late, final boolean early, final ClientVersion client) {
        return this.weft$known(this.listeners).look(packet, late, early, client);
    }

    /** Which of the {@link weft.compat.grim.Moves} has this number. Only for one that somebody acts on, see {@link #weft$look}. */
    @Add
    public int weft$move(final int packet, final ClientVersion client) {
        return this.weft$known(this.listeners).move(packet, client);
    }

    /** Verify mode: calls all that are left out. */
    @Add
    private void weft$prove(final PacketListenerCommon[] all, final PacketListenerCommon[] acting, final PacketPlaySendEvent sent, final boolean early) {
        int next = 0;
        for (final PacketListenerCommon listener : all) {
            if (next < acting.length && acting[next] == listener) {
                ++next;
            } else if (listener.isPreVia() == early) {
                final long before = PassCheck.state(sent.getByteBuf(), sent.isCancelled(), sent.needsReEncode(), sent.getLastUsedWrapper(), sent.hasPostTasks(), sent.hasTasksAfterSend());
                sent.call(listener);
                final long after = PassCheck.state(sent.getByteBuf(), sent.isCancelled(), sent.needsReEncode(), sent.getLastUsedWrapper(), sent.hasPostTasks(), sent.hasTasksAfterSend());
                PassCheck.same("grim.listeners", listener, sent.getPacketType(), before, after);
            }
        }
    }
}
