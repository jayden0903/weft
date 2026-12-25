package weft.net;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.EventLoop;
import io.netty.util.Attribute;
import io.papermc.paper.adventure.PaperAdventure;
import java.util.Arrays;
import java.util.Locale;
import javax.annotation.Nullable;
import net.minecraft.network.Connection;
import net.minecraft.network.Varint21LengthFieldPrepender;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.slf4j.LoggerFactory;
import weft.Switch;
import weft.Weft;
import weft.area.Here;
import weft.lane.PluginChannels;

/** What the {@link Tape} has to know about one connection. */
public final class TapeConnection {

    private static final Switch GROUPS = Switch.of("tapegroups", true);
    private static final Switch ANSWERS = Switch.of("tape.answers", true);

    final Connection connection;
    final Channel channel;
    /** What the connection holds: the channel, or what ProtocolLib has put around it. */
    final Channel seen; // Weft - heavy
    @Nullable
    final weft.compat.protocollib.Injection injection; // Weft - heavy: of ProtocolLib, if that is there
    final TapeReader reader; // of the event loop
    private final Attribute<Locale> language; // of the player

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
    private Pass pass; // null if every packet has to go through all handlers
    private boolean passIsOpen; // nobody has been called since that was looked at
    private Channel out; // where packet objects go
    @Nullable
    private LoopBytes loopBytes;
    private Tape.Segment segment; // a piece of it that is still to be written
    private int from;
    private int to;
    private int count;
    /**
     * Packets that go through the pipeline one by one because a plugin looks at them: written after everybody has been told what he gets,
     * player by player. What the plugin and the server keep for a player is then read once and not for every packet, and what the
     * socket gets for one player lies together in memory.
     *
     * <p>A {@link Packet}, or bytes as the encoder makes them: a whole byte array, or a part of a piece of the tape.</p>
     */
    private Object[] later = new Object[16];
    private long[] laterParts = new long[16];
    private static final long NEWS = Long.MIN_VALUE; // in there
    private static final int AHEAD = 8; // fewer packets than that are not worth it
    private int laterCount;
    private boolean groups;
    private boolean waits; // the pipeline knows that something of this drain is still to be written
    boolean dirty; // written, but not flushed
    boolean left; // and one of the packets would have been flushed at once if no other flush were in the queue
    private boolean listed; // the reader knows it, and its flushes are for this one too
    private boolean news; // the packet that is delivered now would have been flushed at once, see News

    private TapeConnection(final Connection connection, final Channel seen, @Nullable final weft.compat.protocollib.Injection injection, final TapeReader reader) {
        this.connection = connection;
        this.channel = injection == null ? seen : injection.real; // Weft - heavy
        this.seen = seen;
        this.injection = injection;
        this.reader = reader;
        this.language = channel.attr(PaperAdventure.LOCALE_ATTRIBUTE);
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

    /** Whether something was queued earlier, see {@link #unblock}. */
    public boolean isWaiting() {
        return this.waiting;
    }

    /** Whether the packets of this connection have been seen by nobody but the server so far. */
    public static boolean takesBytes(final Connection connection) {
        final TapeConnection found = connection.weft$tape;
        return found != null && found.seen == connection.channel && found.takesBytes;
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

    /**
     * For what this player gets as an answer to his own packet: after everything that was sent to him before, and flushed at once, as with {@code connection.send}. The event loop finds
     * out whether somebody needs an object of the packet, and only then makes one that nobody else has. Otherwise he gets the same bytes as the others.
     *
     * @param quiet whether ProtocolLib has listeners that are known to do nothing with it
     * @return false if the caller has to send him a packet
     */
    boolean answer(final ServerGamePacketListenerImpl listener, final SharedPacket packet, final boolean quiet) {
        final Channel seen = this.connection.channel;
        if (!ANSWERS.on() || seen != this.seen || !this.isReady() || listener.processedDisconnect || listener.weft$sendsWithoutFlush() || !this.connection.weft$sendsAtOnce()
            || this.injection != null && !(quiet ? this.connection.weft$door.letsQuietPast(seen, packet.packet) : this.connection.weft$door.letsPast(seen, packet.packet))) {
            return false;
        }
        final LazySend order = this.connection.weft$lazySend;
        final int number = Weft.VERIFY && Here.owns(listener.player) && !PluginChannels.isAhead() ? order.numberFor(this.injection != null) : 0;
        order.execute(this.channel, null, true, () -> {
            order.writtenIfNumbered(number);
            this.reader.deliver(this, packet);
        });
        return true;
    }

    // ---- event loop

    /** After {@link #answer}. */
    void flushAnswer() {
        if (this.takes != NOTHING && !this.leavesFlush(this.out)) {
            this.dirty = this.left = false;
            this.out.flush();
        }
    }

    /** Event loop: whether a packet that is written to this channel now needs no flush of its own, because one is in the queue. */
    public boolean leavesFlush(final Channel real) {
        if (real != this.channel || !this.listed || !this.reader.leavesFlush()) {
            return false;
        }
        this.dirty = this.left = true;
        return true;
    }

    /** Any thread: what would have been flushed at once in Paper has to go out before the connection is closed. */
    public void beforeClose() {
        final EventLoop loop = this.channel.eventLoop();
        if (!loop.inEventLoop()) {
            try {
                loop.execute(this::beforeClose);
            } catch (final java.util.concurrent.RejectedExecutionException e) {
                // the server has stopped, and nobody writes any more
            }
        } else if (this.owesFlush()) {
            this.flush();
        }
    }

    /** Event loop: whether something is written that Paper would have flushed by now. */
    boolean owesFlush() {
        return this.listed && this.reader.owesFlush(this);
    }

    /** Event loop: from now on the flushes of the reader are for this one too. */
    void listed() {
        this.listed = true;
        final Varint21LengthFieldPrepender prepender = this.channel.pipeline().get(Varint21LengthFieldPrepender.class);
        if (prepender != null && prepender.weft$collector() != null) {
            prepender.weft$collector().tape = this;
        }
    }

    private void begin() {
        this.drain = this.reader.drain;
        this.setWaits(false); // it is not, unless reading was broken off
        if (!this.connection.isConnected()) {
            this.takes = NOTHING;
            return;
        }
        if (this.injection != null) this.injection.beforePacket(); // Weft - heavy
        this.dirty = true;
        // Weft - heavy: if somebody has put another channel there since, he gets the packets one by one and at once, as with any task that was added before
        this.out = this.connection.channel == this.seen ? this.channel : this.connection.channel;
        final StockPipeline pipeline = this.pipeline = this.out == this.channel ? StockPipeline.of(this.connection, this.channel) : null;
        if (pipeline == null || !pipeline.takesBodies()) {
            this.takes = PACKETS;
        } else if (pipeline.takesFrames() && pipeline.collector().begin(pipeline.prepender()) && Tape.isUsualFormat(pipeline.threshold())) {
            this.takes = FRAMES;
        } else {
            this.takes = BODIES;
        }
        this.pass = this.takes == BODIES && Pass.SWITCH.on() && Tape.isUsualFormat(pipeline.threshold()) ? pipeline.pass() : null;
        this.passIsOpen = false;
        this.groups = pipeline != null && (GROUPS.on() || !pipeline.collector().begin(pipeline.prepender()));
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
                this.setWaits(true);
            }
        } else if (this.takes == BODIES) {
            this.news = false;
            final int start = from + Tape.headerLength();
            this.writeBody(segment, segment.bytes, start, to);
        } else if (this.takes == PACKETS) {
            this.news = false;
            this.writeObject(Tape.decode(this.connection, segment, from, to));
        }
    }

    /** Any other packet. */
    void deliver(final SharedPacket packet) {
        this.deliver(packet, packet.news);
    }

    /** @param news whether it has to be flushed at once if a handler waits for it. Not if everything is flushed directly behind it, as with an answer. */
    void deliver(final SharedPacket packet, final boolean news) {
        ++this.connection.weft$sentByLoop;
        if (this.drain != this.reader.drain) {
            this.begin();
        }
        if (this.takes == NOTHING) {
            return;
        }
        this.finish();
        this.news = news;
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

    private void deliverOne(final SharedPacket original) {
        final StockPipeline pipeline = this.pipeline;
        final SharedPacket packet = original.shareable ? original : original.in(this.language);
        final byte[] body = packet == null ? null : packet.body(this.channel, pipeline.encoder());
        if (body == null) {
            this.writeObject(original.packet);
            return;
        }
        if (Weft.VERIFY) {
            packet.verify(this.channel, pipeline.encoder());
        }
        if (this.takes == BODIES) {
            this.writeBody(body, body, 0, body.length);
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
        this.write(packet.packet, this.news);
    }

    private void writeObject(final Packet<?> packet) {
        if (this.groups && this.takes != FRAMES) {
            this.later(packet, 0, 0);
        } else {
            this.write(packet, this.news);
        }
    }

    /** @param source what has these bytes and is not reused */
    private void writeBody(final Object source, final byte[] bytes, final int from, final int to) {
        if (this.groups) {
            this.later(source, from, to);
            return;
        }
        this.passIsOpen = false; // others have got packets since the last one, and a handler of theirs may have changed this pipeline
        if (!this.passes(source, bytes, from, to, this.news)) {
            this.writeBody(bytes, from, to, this.news);
        }
    }

    private void later(final Object what, final int from, final int to) {
        final int count = this.laterCount;
        if (count == 0) {
            this.setWaits(true);
        }
        if (count == this.later.length) {
            this.later = Arrays.copyOf(this.later, count << 1);
            this.laterParts = Arrays.copyOf(this.laterParts, count << 1);
        }
        this.later[count] = what;
        this.laterParts[count] = (this.news ? NEWS : 0L) | (long) from << 32 | to;
        this.laterCount = count + 1;
    }

    /** Everybody has got his packets of this drain. */
    void end() {
        this.finish();
        final int count = this.laterCount;
        if (count == 0) {
            return;
        }
        this.setWaits(false);
        final Object[] later = this.later;
        if (this.pass != null && count >= AHEAD) {
            this.ahead(this.pass, later, count);
        }
        for (int i = 0; i < count && this.takes != NOTHING; ++i) {
            final Object what = later[i];
            final boolean news = (this.laterParts[i] & NEWS) != 0L;
            if (what instanceof final Packet<?> packet) {
                this.write(packet, news);
                continue;
            }
            final byte[] bytes = what instanceof final Tape.Segment segment ? segment.bytes : (byte[]) what;
            final int from = (int) ((this.laterParts[i] & ~NEWS) >>> 32);
            final int to = (int) this.laterParts[i];
            if (!this.passes(what, bytes, from, to, news)) {
                this.writeBody(bytes, from, to, news);
            }
        }
        this.forget();
    }

    /** Tells those who are asked about each of these packets which ones are coming. */
    private void ahead(final Pass pass, final Object[] later, final int count) {
        final TapeReader reader = this.reader;
        if (reader.nextPackets.length < count) {
            reader.nextPackets = new int[count + (count >> 1)];
            reader.nextEntities = new int[count + (count >> 1)];
        }
        final int[] packets = reader.nextPackets, entities = reader.nextEntities;
        int found = 0;
        for (int i = 0; i < count; ++i) {
            final byte[] bytes = later[i] instanceof final Tape.Segment segment ? segment.bytes : later[i] instanceof final byte[] body ? body : null;
            if (bytes == null) {
                continue;
            }
            int at = (int) ((this.laterParts[i] & ~NEWS) >>> 32);
            final int to = (int) this.laterParts[i];
            if (to - at < 3) {
                continue;
            }
            int packet = bytes[at++];
            if (packet < 0) {
                final int more = bytes[at++];
                if (more <= 0) {
                    continue;
                }
                packet = packet & 127 | more << 7;
            }
            int entity = 0;
            for (int shift = 0; at < to && shift < 32; shift += 7) {
                final byte next = bytes[at++];
                entity |= (next & 127) << shift;
                if (next >= 0) {
                    packets[found] = packet;
                    entities[found++] = entity;
                    break;
                }
            }
        }
        pass.ahead(packets, entities, found);
    }

    /** Writes the packet past all handlers if none of them would do anything with it. */
    private boolean passes(final Object source, final byte[] bytes, final int from, final int to, final boolean news) {
        final Pass pass = this.pass;
        if (pass == null) {
            return false;
        }
        if (!this.passIsOpen) {
            if (!pass.isOpen()) {
                this.pass = null; // for the rest of this drain
                return false;
            }
            this.passIsOpen = true;
        }
        final boolean onTape = source instanceof Tape.Segment;
        final int threshold = this.pipeline.threshold();
        if (!onTape && !(WriteCollector.isSmall(bytes.length) && (threshold < 0 || bytes.length < threshold))) {
            return false;
        }
        final int answer = pass.takes(bytes, from, to);
        if (answer == Pass.USUAL) {
            return false;
        }
        if (answer == Pass.GONE) {
            this.passIsOpen = false;
            if (news && pass.isAwaited()) {
                this.channel.flush();
            }
            return true;
        }
        if (pass.hasMoved(bytes, from, to)) {
            this.pass = null;
            return true;
        }
        if (onTape) {
            pass.collector().writeFrames(pass.prepender(), bytes, from - Tape.headerLength(), to, 1); // its length is in front of it
        } else {
            pass.collector().writeBody(pass.prepender(), bytes, threshold);
        }
        return true;
    }

    private void setWaits(final boolean waits) {
        if (this.waits != waits) {
            this.waits = waits;
            this.pipeline.encoder().weft$waiting = waits ? this : null;
            this.pipeline.collector().waiting = waits ? this : null;
        }
    }

    /**
     * Somebody writes to this player past the tape, while it is read: a plugin that has seen a packet for another player. As in
     * Paper, what was sent to this player before comes first.
     */
    public void writeNow() {
        try {
            this.end();
        } catch (final Throwable e) {
            this.fail(e);
        }
    }

    private void forget() {
        if (this.later.length > 4096) { // after a burst
            this.later = new Object[16];
            this.laterParts = new long[16];
        } else {
            Arrays.fill(this.later, 0, this.laterCount, null);
        }
        this.laterCount = 0;
    }

    /** Something went wrong with a packet for this player. The same as in {@code Connection.doSendPacket}. */
    void fail(final Throwable cause) {
        this.takes = NOTHING; // for the rest of this drain
        this.segment = null;
        this.setWaits(false);
        this.forget();
        LoggerFactory.getLogger(TapeConnection.class).error("NetworkException: {}", this.connection.getPlayer(), cause);
        this.connection.disconnect(Component.translatable("disconnect.genericReason", "Internal Exception: " + cause.getMessage()));
    }

    private void write(final Packet<?> packet, final boolean news) {
        this.passIsOpen = false;
        // Weft - heavy: not into the proxy, which would ask again
        if (news) {
            this.connection.weft$writeNews(this.out, packet);
        } else {
            this.connection.weft$write(this.out, packet);
        }
    }

    private void writeBody(final byte[] bytes, final int from, final int to, final boolean news) {
        this.passIsOpen = false;
        final PacketPromise promise = new PacketPromise(this.channel);
        final ByteBuf packet;
        if (LoopBytes.SWITCH.on()) { // these bytes never change any more
            packet = (this.loopBytes = LoopBytes.here(this.loopBytes)).show(this.channel.alloc(), bytes, from, to, 0);
        } else {
            packet = this.channel.alloc().directBuffer(Math.max(to - from, 256)).writeBytes(bytes, from, to - from);
        }
        this.pipeline.encoderContext().write(packet, promise);
        promise.fireExceptionOnFailure();
        if (news && promise.isHeard()) {
            this.channel.flush();
        }
    }

    /** Writes what {@link #deliver} has put together. */
    private void finish() {
        final Tape.Segment segment = this.segment;
        if (segment != null) {
            this.segment = null;
            this.setWaits(false);
            this.pipeline.collector().writeFrames(this.pipeline.prepender(), segment.bytes, this.from, this.to, this.count);
        }
    }

    void flush() {
        this.dirty = this.left = false;
        if (this.connection.isConnected()) {
            if (this.injection != null) this.injection.beforeFlush(); // Weft - heavy
            this.channel.flush();
        }
    }
}
