package weft.compat.protocollib;

import io.netty.channel.Channel;
import java.util.Map;
import java.util.Set;
import net.minecraft.network.protocol.Packet;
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
        final Task task = new Task(packet);
        Verify.check("protocollib.nobody", this.library.calls.processOutbound(this.injector, task) == task, () -> "ProtocolLib does something with " + packet.type());
    }

    /** Verify mode: whether ProtocolLib would come to the call of the listeners. */
    void verifyListeners(final Object type, final Packet<?> packet) {
        final Bridge calls = this.library.calls;
        Verify.check("protocollib.listeners", calls.isPlaying(this.injector) && calls.typeOf(packet.getClass()) == type
            && calls.hasOutboundListener(this.manager, type) && !calls.hasMainThreadListener(this.manager, type), () -> "nobody of the expected kind listens to " + type);
    }
}
