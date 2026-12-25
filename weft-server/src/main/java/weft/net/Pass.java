package weft.net;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.network.CompressionEncoder;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The way past the handlers between the encoder and the compressor, for packets that all of them would hand on as they are. Such a packet
 * goes straight into the {@link WriteCollector}: no buffer, no promise, nobody is called.
 *
 * <p>Only if every handler there is a {@link PacketWatcher}. They are asked for each packet at the moment it is written, so everything that they
 * write themselves keeps its place. One of them may do something of his own at that moment, see {@link PacketWatcher#DOES}. On the event loop only.</p>
 */
public final class Pass {

    public static final Switch SWITCH = Switch.of("pass", true);

    private final ChannelHandlerContext[] way; // from the encoder to the prepender, to notice a change
    private final PacketWatcher[] watchers;
    private final ChannelHandlerContext[] watcherContexts;
    private final ChannelHandlerContext prepender;
    @Nullable
    private final CompressionEncoder compressor;
    @Nullable
    private final ChannelHandlerContext compressorContext;
    private long past; // packets that went this way
    private int called = -1; // who may have written something when he was told of the last packet
    /** For the next packet that somebody is given. Nearly nobody wants to know when it has been written, then it is still new. */
    @Nullable
    private PacketPromise promise;
    private boolean awaited; // but this time somebody does

    private Pass(final List<ChannelHandlerContext> way, final List<ChannelHandlerContext> watchers, @Nullable final ChannelHandlerContext compressor) {
        this.way = way.toArray(new ChannelHandlerContext[0]);
        this.watcherContexts = watchers.toArray(new ChannelHandlerContext[0]);
        this.watchers = new PacketWatcher[this.watcherContexts.length];
        for (int i = 0; i < this.watchers.length; ++i) {
            this.watchers[i] = (PacketWatcher) this.watcherContexts[i].handler();
        }
        this.prepender = this.way[this.way.length - 1];
        this.compressorContext = compressor;
        this.compressor = compressor == null ? null : (CompressionEncoder) compressor.handler();
    }

    /** Null if there is a handler that is not known, or none at all. */
    @Nullable
    static Pass between(final ChannelHandlerContext encoder, final ChannelHandlerContext prepender) {
        final List<ChannelHandlerContext> way = new ArrayList<>();
        final List<ChannelHandlerContext> watchers = new ArrayList<>();
        ChannelHandlerContext compressor = null;
        way.add(encoder);
        for (ChannelHandlerContext context = encoder; context != prepender; ) {
            context = Handlers.previous(context);
            if (context == null) {
                return null;
            }
            way.add(context);
            final ChannelHandler handler = context.handler();
            if (context == prepender || !Handlers.seesWrites(handler) || Handlers.isIgnored(context.name())) {
                continue;
            }
            if (compressor != null) {
                return null; // sees compressed packets
            }
            if (handler.getClass() == CompressionEncoder.class) {
                compressor = context;
            } else if (isWatcher(handler)) {
                watchers.add(context);
            } else {
                return null;
            }
        }
        return watchers.isEmpty() ? null : new Pass(way, watchers, compressor);
    }

    /** A class that inherits from one may do more. */
    private static boolean isWatcher(final ChannelHandler handler) {
        return handler instanceof PacketWatcher && List.of(handler.getClass().getInterfaces()).contains(PacketWatcher.class);
    }

    /** Whether the same handlers are still there and the prepender takes packets from here. Has to be asked again after anybody else was called. */
    public boolean isOpen() {
        if (!SWITCH.on()) {
            return false;
        }
        final ChannelHandlerContext[] way = this.way;
        for (int i = 1; i < way.length; ++i) {
            if (Handlers.previous(way[i - 1]) != way[i]) {
                return false;
            }
        }
        return this.prepender.channel().isOpen() && this.collector() instanceof final WriteCollector collector && collector.begin(this.prepender);
    }

    /** The same for a packet that the encoder has. */
    public boolean isOpen(final ChannelHandlerContext encoder) {
        return this.way[0] == encoder && this.isOpen();
    }

    /** What {@link #takes(byte[], int, int)} says: the packet has to go through all of them. */
    static final int USUAL = 0;
    /** Nobody would do anything with it, or it has been done. It has to be written past them now. */
    static final int PAST = 1;
    /** It has been written, or somebody does not want it to be. */
    static final int GONE = 2;

    /** Before {@link #takes(byte[], int, int)} for these packets, see {@link PacketWatcher#weft$ahead}. */
    void ahead(final int[] packets, final int[] entities, final int count) {
        for (final PacketWatcher watcher : this.watchers) {
            watcher.weft$ahead(packets, entities, count);
        }
    }

    int takes(final byte[] bytes, final int from, final int to) {
        if (to - from < 2 || bytes[from] < 0 && bytes[from + 1] <= 0) {
            return USUAL;
        }
        final int first = bytes[from];
        final int packet = first >= 0 ? first : first & 127 | bytes[from + 1] << 7;
        boolean asks = false;
        int does = -1;
        for (int i = 0; i < this.watchers.length; ++i) {
            final int answer = this.watchers[i].weft$look(packet);
            if (answer == PacketWatcher.ACTS || answer == PacketWatcher.DOES && does >= 0) {
                return USUAL;
            }
            asks |= answer == PacketWatcher.ASKS;
            if (answer == PacketWatcher.DOES) {
                does = i;
            }
        }
        if (asks) {
            int entity = 0;
            int at = first >= 0 ? from + 1 : from + 2;
            for (int shift = 0; ; shift += 7) {
                if (at == to || shift > 28) {
                    return USUAL;
                }
                final byte next = bytes[at++];
                entity |= (next & 127) << shift;
                if (next >= 0) {
                    break;
                }
            }
            if (this.isHis(packet, entity)) {
                return USUAL;
            }
        }
        if (Weft.VERIFY) {
            this.prove(Unpooled.wrappedBuffer(bytes, from, to - from), does);
        }
        this.called = -1;
        if (does >= 0) {
            final int did = this.watchers[does].weft$do(this.watcherContexts[does], packet, bytes, from, to);
            if (did == PacketWatcher.CANNOT) {
                return this.give(does, bytes, from, to);
            }
            if (did == PacketWatcher.WROTE) {
                this.called = does;
            }
        }
        this.missed();
        return PAST;
    }

    /** One of them gets the packet and nothing else: no promise, and nobody has to be found who comes next. */
    private int give(final int who, final byte[] bytes, final int from, final int to) {
        final ChannelHandlerContext context = this.watcherContexts[who];
        final ByteBuf packet = Lent.take(context.alloc(), to - from).writeBytes(bytes, from, to - from);
        PacketPromise promise = this.promise;
        if (promise == null) {
            this.promise = promise = new PacketPromise(context.channel());
        }
        int did;
        try {
            did = this.watchers[who].weft$give(context, packet, promise);
        } catch (final Throwable e) { // as with every handler that throws something when it is given a packet
            packet.release();
            this.promise = null;
            this.missedBefore(who);
            promise.fireExceptionOnFailure();
            promise.tryFailure(e);
            this.awaited = false;
            return GONE;
        }
        if (did == PacketWatcher.CANNOT) {
            Lent.back(packet);
            return USUAL;
        }
        if (Weft.VERIFY && did != PacketWatcher.CHANGED) {
            final ByteBuf before = Unpooled.wrappedBuffer(bytes, from, to - from);
            Verify.check("pass.given", packet.equals(before), () -> "packet " + packet(before) + " is another one now");
        }
        this.called = who;
        if (did != PacketWatcher.CHANGED && !promise.isHeard()) {
            Lent.back(packet);
            this.missed();
            return PAST;
        }
        this.promise = null;
        this.missedBefore(who);
        this.handOn(context, packet, promise);
        promise.fireExceptionOnFailure();
        this.awaited = promise.isHeard();
        return GONE;
    }

    private void handOn(final ChannelHandlerContext context, final ByteBuf packet, final ChannelPromise promise) {
        if (packet.isReadable()) {
            context.write(packet, promise);
        } else {
            packet.release();
            promise.trySuccess();
        }
    }

    /** After {@link #GONE}: whether somebody wants to know when the packet has been written. */
    boolean isAwaited() {
        return this.awaited;
    }

    /**
     * After {@link #takes(byte[], int, int)}: somebody has written packets, and then this is no longer the way. The packet has been written from the place on
     * that it had come to.
     */
    boolean hasMoved(final byte[] bytes, final int from, final int to) {
        if (this.called < 0 || this.isOpen()) {
            return false;
        }
        final ChannelHandlerContext context = this.watcherContexts[this.called];
        final PacketPromise promise = new PacketPromise(context.channel());
        context.write(context.alloc().directBuffer(to - from).writeBytes(bytes, from, to - from), promise);
        promise.fireExceptionOnFailure();
        return true;
    }

    /**
     * The same for a packet that somebody has a promise for.
     *
     * @param bytes stay the caller's
     */
    public int takes(final ByteBuf bytes, final ChannelPromise promise) {
        final int packet = packet(bytes);
        if (packet < 0) {
            return USUAL;
        }
        int does = -1;
        for (int i = 0; i < this.watchers.length; ++i) {
            if (!ignores(this.watchers[i], bytes, packet)) {
                if (does >= 0 || this.watchers[i].weft$look(packet) != PacketWatcher.DOES) {
                    return USUAL;
                }
                does = i;
            }
        }
        if (Weft.VERIFY) {
            this.prove(bytes, does);
        }
        if (does >= 0) {
            final ChannelHandlerContext context = this.watcherContexts[does];
            final int did;
            try {
                did = this.watchers[does].weft$give(context, bytes, promise);
            } catch (final Throwable e) {
                this.missedBefore(does);
                promise.tryFailure(e);
                return GONE;
            }
            if (did == PacketWatcher.CANNOT) {
                return USUAL;
            }
            if (did == PacketWatcher.CHANGED || !this.isOpen()) {
                this.missedBefore(does);
                this.handOn(context, context.alloc().directBuffer(Math.max(bytes.readableBytes(), 256)).writeBytes(bytes, bytes.readerIndex(), bytes.readableBytes()), promise);
                return GONE;
            }
        }
        this.missed();
        return PAST;
    }

    /** As the encoder says it to its caller. */
    public static boolean isPast(final int answer) {
        return answer == PAST;
    }

    public static boolean isGone(final int answer) {
        return answer == GONE;
    }

    /** Whether this one would hand on the packet as it is, see {@link PacketWatcher}. */
    public static boolean ignores(final PacketWatcher watcher, final ByteBuf bytes) {
        final int packet = packet(bytes);
        return packet >= 0 && ignores(watcher, bytes, packet);
    }

    private static boolean ignores(final PacketWatcher watcher, final ByteBuf bytes, final int packet) {
        final int answer = watcher.weft$look(packet);
        if (answer != PacketWatcher.ASKS) {
            return answer == PacketWatcher.IGNORES;
        }
        int entity = 0;
        int at = bytes.readerIndex() + (packet < 128 ? 1 : 2);
        for (int shift = 0; ; shift += 7) {
            if (at >= bytes.writerIndex() || shift > 28) {
                return false;
            }
            final byte next = bytes.getByte(at++);
            entity |= (next & 127) << shift;
            if (next >= 0) {
                return !watcher.weft$isHis(entity);
            }
        }
    }

    /** The number in front, -1 if it is not one of the usual ones or nothing comes after it. */
    private static int packet(final ByteBuf bytes) {
        final int from = bytes.readerIndex();
        if (bytes.writerIndex() - from < 2) {
            return -1;
        }
        final int first = bytes.getByte(from);
        if (first >= 0) {
            return first;
        }
        final int second = bytes.getByte(from + 1);
        return second <= 0 ? -1 : first & 127 | second << 7; // 0: a longer way to write a small number
    }

    private boolean isHis(final int packet, final int entity) {
        for (final PacketWatcher watcher : this.watchers) {
            if (watcher.weft$look(packet) == PacketWatcher.ASKS && watcher.weft$isHis(entity)) {
                return true;
            }
        }
        return false;
    }

    /** How many packets went past the handlers so far. */
    public long past() {
        return this.past;
    }

    /** This one was given the packet, and those behind him get it from him. */
    private void missedBefore(final int who) {
        for (int i = 0; i < who; ++i) {
            this.watchers[i].weft$missed();
        }
    }

    private void missed() {
        ++this.past;
        for (final PacketWatcher watcher : this.watchers) {
            watcher.weft$missed();
        }
    }

    /** @param without this one, who is told of it */
    private void prove(final ByteBuf bytes, final int without) {
        final WriteCollector collector = this.collector();
        final long before = collector.collected();
        for (int i = 0; i < this.watchers.length; ++i) {
            if (i != without) {
                prove(this.watcherContexts[i], this.watchers[i], bytes);
            }
        }
        final long after = collector.collected();
        Verify.check("pass.answers", before == after, () -> (after - before) + " packets written because of packet " + packet(bytes));
    }

    /** {@link Weft#VERIFY}: this handler does with a copy what it was not asked to do. */
    public static void prove(final ChannelHandlerContext context, final PacketWatcher watcher, final ByteBuf bytes) {
        final ByteBuf copy = Unpooled.copiedBuffer(bytes);
        try {
            final String did = watcher.weft$prove(context, copy);
            Verify.check("pass.packets", did == null && copy.equals(bytes),
                () -> watcher.getClass().getName() + " with packet " + packet(bytes) + ": " + (did == null ? "other bytes" : did));
        } finally {
            copy.release();
        }
    }

    public ChannelHandlerContext prepender() {
        return this.prepender;
    }

    public WriteCollector collector() {
        return ((net.minecraft.network.Varint21LengthFieldPrepender) this.prepender.handler()).weft$collector();
    }

    @Nullable
    public CompressionEncoder compressor() {
        return this.compressor;
    }

    @Nullable
    public ChannelHandlerContext compressorContext() {
        return this.compressorContext;
    }
}
