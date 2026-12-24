package weft.net;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import org.slf4j.LoggerFactory;
import weft.Weft;

/** What the {@link Tape} has to know about one connection. */
public final class TapeConnection {

    final Connection connection;
    final Channel channel;
    /** What the connection holds: the channel, or what ProtocolLib has put around it. */
    final Channel seen; // Weft - heavy
    @Nullable
    final weft.compat.protocollib.Injection injection; // Weft - heavy: of ProtocolLib, if that is there
    final TapeReader reader; // of the event loop

    /** Where the server finds this connection by a number. Written by the thread of the level. */
    volatile Place place;
    /** Whether something has to be sent that was queued earlier, so that every packet must take the way of {@link Connection#send}. */
    private volatile boolean waiting;
    private volatile boolean closed;
    /** Whether some handler of this connection needs the packet objects. Written by the event loop. */
    volatile boolean wantsPackets;
    /** Whether that has been looked at, and nobody does. Written by the event loop. */
    private volatile boolean takesBytes;

    /** Not the roster itself: it would keep players of that time in memory for as long as this one is online. */
    record Place(Roster.Bits direct, Roster.Bits wantsPackets, int number) {
    }

    // event loop only
    private static final int NOTHING = 0; // the connection is gone
    private static final int FRAMES = 1; // finished packets with their lengths
    private static final int BODIES = 2; // packets as the encoder makes them
    private static final int PACKETS = 3; // everything else
    private long drain; // the one that the next two belong to
    private int takes;
    private StockPipeline pipeline;
    private Channel out; // where packet objects go
    private Tape.Segment segment; // a piece of it that is still to be written
    private int from;
    private int to;
    private int count;
    /**
     * Packets that go through the pipeline one by one and to the socket one by one: written after the others have theirs,
     * so that what the socket gets for one player lies together in memory.
     */
    private final List<Packet<?>> later = new ArrayList<>();
    private boolean collects;
    boolean dirty; // written, but not flushed

    private TapeConnection(final Connection connection, final Channel seen, @Nullable final weft.compat.protocollib.Injection injection, final TapeReader reader) {
        this.connection = connection;
        this.channel = injection == null ? seen : injection.real; // Weft - heavy
        this.seen = seen;
        this.injection = injection;
        this.reader = reader;
    }

    /** On the thread of the level. Null if every packet for this connection has to be sent on its own. */
    @Nullable
    static TapeConnection of(final Connection connection) {
        final Channel seen = connection.channel;
        TapeConnection found = connection.weft$tape;
        if (found != null && found.seen == seen) {
            return found;
        }
        final weft.compat.protocollib.Injection injection = connection.weft$door.injection(seen); // Weft - heavy
        final Channel channel = injection == null ? seen : injection.real;
        found = null;
        if (channel != null && StockPipeline.isServerConnection(connection) && StockPipeline.isStockChannel(channel)) {
            final TapeReader reader = NetLoops.reader(channel.eventLoop());
            if (reader != null) {
                found = new TapeConnection(connection, seen, injection, reader);
                reader.add(found);
            }
        }
        connection.weft$tape = found;
        if (found != null && !connection.weft$sendsAtOnce()) { // asked after other threads can see the object
            found.waiting = true;
        }
        return found;
    }

    /**
     * Whether the packets of this connection have been seen by nobody but the server so far. Never so if ProtocolLib watches it:
     * its listeners may write something else into the object for each player, so each one needs his own, as on Paper.
     */
    public static boolean takesBytes(final Connection connection) {
        final TapeConnection found = connection.weft$tape;
        return found != null && found.injection == null && found.seen == connection.channel && found.takesBytes;
    }

    /** Whether the tape may be used for this connection. If not, packets have to be sent on their own. */
    boolean isReady() {
        return !this.waiting && !this.closed && !this.connection.weft$door.hasKept();
    }

    /** Any thread: a packet was queued, everything that comes later has to be queued too. */
    public void block() {
        synchronized (this.connection.weft$door) {
            this.waiting = true;
            this.setDirect(true);
        }
    }

    /** Before a packet is put down for the server thread: until {@link #given} everything for this player takes that way, so that nothing overtakes it. */
    public static void keep(final Connection connection) {
        synchronized (connection.weft$door) {
            if (connection.weft$door.addKept(1) == 1) {
                final TapeConnection found = connection.weft$tape;
                if (found != null) {
                    found.setDirect(true);
                }
            }
        }
    }

    /** Server thread: the event loop has the packet. */
    public static void given(final Connection connection) {
        synchronized (connection.weft$door) {
            if (connection.weft$door.addKept(-1) == 0) {
                final TapeConnection found = connection.weft$tape;
                if (found != null && found.isReady()) {
                    found.setDirect(false);
                }
            }
        }
    }

    /** Main thread: the queue was empty a moment ago. */
    public void unblock() {
        if (!this.waiting) {
            return;
        }
        synchronized (this.connection.weft$door) {
            this.waiting = false;
            if (this.isReady()) {
                this.setDirect(false);
            }
        }
        if (!this.connection.weft$sendsAtOnce()) { // another thread was faster
            this.block();
        }
    }

    /** The server ignores everything that is sent to this player from now on. */
    public void close() {
        synchronized (this.connection.weft$door) {
            this.closed = true;
            this.setDirect(true);
        }
    }

    private void setDirect(final boolean direct) {
        final Place place = this.place;
        if (place != null) {
            place.direct.set(place.number, direct);
        }
    }

    // ---- event loop

    private void begin() {
        this.drain = this.reader.drain;
        if (!this.connection.isConnected()) {
            this.takes = NOTHING;
            return;
        }
        if (this.injection != null) this.injection.beforePacket(); // Weft - heavy
        this.dirty = true;
        // Weft - heavy: if somebody has put another channel there since, he gets the packets one by one, as with any task that was added before
        this.out = this.connection.channel == this.seen ? this.channel : this.connection.channel;
        final StockPipeline pipeline = this.pipeline = this.out == this.channel ? StockPipeline.of(this.connection, this.channel) : null;
        if (pipeline == null || !pipeline.takesBodies()) {
            this.takes = PACKETS;
            this.collects = pipeline != null && pipeline.collector() != null && pipeline.collector().begin(pipeline.prepender());
        } else if (pipeline.takesFrames() && pipeline.collector().begin(pipeline.prepender()) && Tape.isUsualFormat(pipeline.threshold())) {
            this.takes = FRAMES;
        } else {
            this.takes = BODIES;
        }
        final boolean wantsPackets = this.takes == PACKETS;
        if (this.takesBytes == wantsPackets) {
            this.takesBytes = !wantsPackets;
        }
        if (wantsPackets != this.wantsPackets) {
            this.wantsPackets = wantsPackets;
            final Place place = this.place;
            if (place != null) {
                place.wantsPackets.set(place.number, wantsPackets);
            }
        }
        this.reader.touched.add(this);
    }

    /** The bytes of one packet with its length. */
    void deliver(final Tape.Segment segment, final int from, final int to) {
        ++this.connection.weft$sentByLoop;
        if (this.drain != this.reader.drain) {
            this.begin();
        }
        if (this.takes == FRAMES) {
            if (this.segment == segment && this.to == from) {
                this.to = to;
                ++this.count;
            } else {
                this.finish();
                this.segment = segment;
                this.from = from;
                this.to = to;
                this.count = 1;
            }
        } else if (this.takes == BODIES) {
            final int start = from + Tape.headerLength();
            this.writeBody(this.channel.alloc().directBuffer(to - start).writeBytes(segment.bytes, start, to - start));
        } else if (this.takes == PACKETS) {
            this.writeObject(Tape.decode(this.connection, segment, from, to));
        }
    }

    /** Any other packet. */
    void deliver(final SharedPacket packet) {
        ++this.connection.weft$sentByLoop;
        if (this.drain != this.reader.drain) {
            this.begin();
        }
        if (this.takes == NOTHING) {
            return;
        }
        this.finish();
        final SharedPacket[] parts = this.takes == PACKETS ? null : packet.parts(this.pipeline);
        if (parts != null) {
            for (final SharedPacket part : parts) {
                this.deliverOne(part);
            }
        } else if (this.takes == PACKETS) {
            this.writeObject(packet.object(this.connection));
        } else {
            this.deliverOne(packet);
        }
    }

    private void deliverOne(final SharedPacket packet) {
        final StockPipeline pipeline = this.pipeline;
        final byte[] body = packet.shareable ? packet.body(this.channel, pipeline.encoder()) : null;
        if (body == null) {
            this.write(packet.packet);
            return;
        }
        if (Weft.VERIFY) {
            packet.verify(this.channel, pipeline.encoder());
        }
        if (this.takes == BODIES) {
            this.writeBody(this.channel.alloc().directBuffer(body.length).writeBytes(body));
        } else if (body.length < (pipeline.threshold() < 0 ? Integer.MAX_VALUE : pipeline.threshold()) && WriteCollector.isSmall(body.length)) {
            pipeline.collector().writeBody(pipeline.prepender(), body, pipeline.threshold());
        } else {
            this.write(packet, pipeline);
        }
    }

    private void write(final SharedPacket packet, final StockPipeline pipeline) {
        try {
            if (packet.frame().send(this.channel, pipeline)) {
                return;
            }
        } catch (final Exception e) {
            // the normal path knows how to handle it
        }
        this.write(packet.packet);
    }

    private void writeObject(final Packet<?> packet) {
        if (this.collects) {
            this.write(packet);
        } else {
            this.later.add(packet);
        }
    }

    /** Everybody has got his packets of this drain. */
    void end() {
        this.finish();
        if (!this.later.isEmpty()) {
            for (int i = 0; i < this.later.size(); ++i) {
                this.write(this.later.get(i));
            }
            this.later.clear();
        }
    }

    /** Something went wrong with a packet for this player. The same as in {@code Connection.doSendPacket}. */
    void fail(final Throwable cause) {
        this.takes = NOTHING; // for the rest of this drain
        this.segment = null;
        this.later.clear();
        LoggerFactory.getLogger(TapeConnection.class).error("NetworkException: {}", this.connection.getPlayer(), cause);
        this.connection.disconnect(Component.translatable("disconnect.genericReason", "Internal Exception: " + cause.getMessage()));
    }

    private void write(final Packet<?> packet) {
        this.connection.weft$write(this.out, packet); // Weft - heavy: not into the proxy, which would ask again
    }

    private void writeBody(final ByteBuf body) {
        final PacketPromise promise = new PacketPromise(this.channel);
        this.pipeline.encoderContext().write(body, promise);
        promise.fireExceptionOnFailure();
    }

    /** Writes what {@link #deliver} has put together. */
    private void finish() {
        final Tape.Segment segment = this.segment;
        if (segment != null) {
            this.segment = null;
            this.pipeline.collector().writeFrames(this.pipeline.prepender(), segment.bytes, this.from, this.to, this.count);
        }
    }

    void flush() {
        this.dirty = false;
        if (this.connection.isConnected()) {
            if (this.injection != null) this.injection.beforeFlush(); // Weft - heavy
            this.channel.flush();
        }
    }
}
