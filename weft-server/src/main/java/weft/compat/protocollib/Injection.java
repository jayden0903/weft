package weft.compat.protocollib;

import io.netty.channel.Channel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import weft.Verify;
import weft.area.Here;
import weft.team.Team;

/** One connection that a known ProtocolLib has put its proxy around. */
public final class Injection {

    final ProtocolLib library;
    final Channel proxy;
    public final Channel real;
    final Object injector;
    final Object manager; // of the listeners
    final Object processor; // of what happens after a packet was sent
    // Packets that a plugin sends through ProtocolLib have an entry here until they come by.
    private final Map<?, ?> markers;
    private final Set<?> skipped;
    /** Whether the next packet that this thread writes to the proxy has been looked at. */
    private final ThreadLocal<Boolean> processed;

    Injection(final ProtocolLib library, final Channel proxy, final Channel real, final Object injector, final Object manager, final Object processor,
              final Map<?, ?> markers, final Set<?> skipped, final ThreadLocal<Boolean> processed) {
        this.library = library;
        this.proxy = proxy;
        this.real = real;
        this.injector = injector;
        this.manager = manager;
        this.processor = processor;
        this.markers = markers;
        this.skipped = skipped;
        this.processed = processed;
    }

    /** Whether no packet is on its way that ProtocolLib treats in another way than the others. */
    boolean isUnmarked() {
        return this.markers.isEmpty() && this.skipped.isEmpty();
    }

    /** Event loop: packets are written past the proxy. Leaves behind what is there after a task that writes a packet. */
    public void beforePacket() {
        this.processed.set(Boolean.FALSE);
    }

    /** Event loop: the same for a task that only flushes. */
    public void beforeFlush() {
        this.processed.set(Boolean.TRUE);
    }

    /** Verify mode: a task that writes a packet, as ProtocolLib expects it. */
    private record Task(Packet<?> packet) implements Runnable {
        @Override
        public void run() {
        }
    }

    /** Verify mode: whether ProtocolLib has nothing to do with this packet. */
    void verifyNobody(final Packet<?> packet) {
        if (!Here.onServerThread() || Team.isRunning()) { // only the question: what ProtocolLib itself does is made for one thread
            final Bridge calls = this.library.calls;
            Verify.check("protocollib.nobody", !calls.hasOutboundListener(this.manager, calls.typeOf(packet.getClass())), () -> "somebody listens to " + packet.type());
            return;
        }
        if (packet instanceof final ClientboundBundlePacket bundle) {
            this.verifyBundle("protocollib.nobody", bundle.subPackets());
            return;
        }
        final Task task = new Task(packet);
        Verify.check("protocollib.nobody", this.library.calls.processOutbound(this.injector, task) == task, () -> "ProtocolLib does something with " + packet.type());
    }

    // Weft start - quiet
    /** Verify mode: calls the listeners that were left out, and looks whether they really do nothing. */
    void verifyQuiet(final net.minecraft.network.Connection connection, final Packet<?> packet, final Object before, final java.util.List<String> names) {
        final Task task = new Task(packet);
        final boolean same = this.library.calls.processOutbound(this.injector, task) == task;
        Verify.check("quiet.packets", same && task.packet == packet && bytes(connection, packet).equals(before),
            () -> (same ? "" : "cancelled, exchanged or marked: ") + packet.type() + ", one of " + names);
    }

    static Object bytes(final net.minecraft.network.Connection connection, final Packet<?> packet) {
        final io.netty.buffer.ByteBuf buffer = io.netty.buffer.Unpooled.buffer();
        @SuppressWarnings("unchecked") final net.minecraft.network.codec.StreamCodec<io.netty.buffer.ByteBuf, Packet<?>> codec
            = (net.minecraft.network.codec.StreamCodec<io.netty.buffer.ByteBuf, Packet<?>>) (Object) connection.weft$playProtocol.codec();
        codec.encode(buffer, packet);
        return buffer;
    }
    // Weft end - quiet

    /** Verify mode, when no listener does anything with these packets: ProtocolLib itself has to come to a bundle of the same ones. It takes each bundle apart. */
    void verifyBundle(final String check, final Iterable<Packet<? super ClientGamePacketListener>> parts) {
        final List<Packet<? super ClientGamePacketListener>> before = new ArrayList<>();
        parts.forEach(before::add);
        final ClientboundBundlePacket bundle = new ClientboundBundlePacket(new ArrayList<>(before));
        final Bridge calls = this.library.calls;
        final Object result = calls.packetOf(calls.callListeners(this.injector, this.manager, this.library.bundleType, bundle));
        final List<Packet<?>> after = new ArrayList<>();
        bundle.subPackets().forEach(after::add);
        boolean same = result == bundle && after.size() == before.size();
        for (int i = 0; same && i < after.size(); ++i) {
            same = after.get(i) == before.get(i);
        }
        Verify.check(check, same, () -> after + " instead of " + before);
    }

    /**
     * Verify mode: whether ProtocolLib would come to the call of the listeners.
     *
     * @param mainThread whether some of them may want the server thread, which is the one that calls them
     */
    void verifyListeners(final Object type, final Packet<?> packet, final boolean mainThread) {
        final Bridge calls = this.library.calls;
        Verify.check("protocollib.listeners", calls.isPlaying(this.injector) && calls.typeOf(packet.getClass()) == type
            && calls.hasOutboundListener(this.manager, type) && (mainThread || !calls.hasMainThreadListener(this.manager, type)), () -> "nobody of the expected kind listens to " + type);
    }
}
