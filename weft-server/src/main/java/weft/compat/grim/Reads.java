package weft.compat.grim;

import com.mojang.logging.LogUtils;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.EventLoop;
import io.netty.util.concurrent.FastThreadLocal;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.ref.WeakReference;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import weft.Switch;

/**
 * GrimAC reads what the server sends to a player, from the bytes. What an entity wears, its metadata and its attributes go
 * to everybody who sees it, and were read again for each of them. Here a network thread remembers what it has read last,
 * by all of the bytes, and what they were read with.
 *
 * <p>What is found is given on in the way PacketEvents itself gives it from one listener to the next
 * ({@code PacketWrapper.copy}). What GrimAC changes is the reader's own: the modifiers of an attribute. What is about the
 * player himself is always read, as GrimAC takes parts out of that list. A content that could not be read is never
 * remembered, so it is read again and complained about again, each time.</p>
 *
 * <p>What somebody wears is only remembered as "can be read". Nearly nobody looks into the list, so it is made when
 * somebody does, see {@link LateList}.</p>
 *
 * <p>Items that were read know the connection they were read for. So what was read is gone after a second without use, and
 * soon after this connection has closed.</p>
 */
public final class Reads implements Runnable {

    public static final Switch SWITCH = Grim.part("reads");

    private static final int SIZE = 1024; // a power of two
    static final int MAX_BYTES = 8192;
    /** Every sweep makes everything older by one, and what is older than this is gone. */
    static final int SWEEP_MILLIS = 400;
    private static final int OLD = 1;
    /** Bytes alone belong to nobody, so they may stay longer. */
    private static final int CONTENT_OLD = 75;

    private static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.nativeOrder());

    /** Bytes that were read without an error, and everything else that decides about what comes out. */
    private static class Content {

        final Class<?> type;
        final Object server;
        final Object client;
        final Object registries;
        final byte[] bytes;
        /** how many of the bytes were read */
        final int read;
        /** sweeps since the last use; about right is enough */
        int age;

        Content(final Class<?> type, final Object server, final Object client, final Object registries, final byte[] bytes, final int read) {
            this.type = type;
            this.server = server;
            this.client = client;
            this.registries = registries;
            this.bytes = bytes;
            this.read = read;
        }

        final boolean is(final Class<?> type, final Object server, final Object client, final Object registries, final byte[] bytes, final int length) {
            return this.type == type && this.server == server && this.client == client && this.registries == registries
                && Arrays.equals(this.bytes, 0, this.bytes.length, bytes, 0, length);
        }
    }

    private static final class Kept extends Content {

        final Channel channel;
        final Object wrapper;

        Kept(final Class<?> type, final Object server, final Object client, final Object registries, final byte[] bytes, final int read, final Channel channel, final Object wrapper) {
            super(type, server, client, registries, bytes, read);
            this.channel = channel;
            this.wrapper = wrapper;
        }
    }

    private static final FastThreadLocal<Reads> HERE = new FastThreadLocal<>() {
        @Override
        protected Reads initialValue() {
            return new Reads();
        }
    };

    /** For all threads. What is in it never changes, and if two write at once, one of them has to read again. */
    private static final Content[] CONTENTS = new Content[SIZE];
    private static final AtomicBoolean SWEEPING = new AtomicBoolean();

    /** The listeners that were looked at last, and whether all of them are GrimAC's. */
    private record Listeners(WeakReference<Object[]> array, boolean known) {
    }

    private static volatile @Nullable Listeners listeners;

    private final Kept[] kept = new Kept[SIZE];
    private boolean sweeping;

    // the question that was asked last
    private final byte[] bytes = new byte[MAX_BYTES];
    private @Nullable Channel channel;
    private @Nullable ByteBuf buffer;
    private int id;
    /** where the number of the entity ends */
    private int behindId;
    private int start;
    private int length;
    private int slot;

    private Reads() {
    }

    /** Access to the listeners of PacketEvents' event manager. */
    public static VarHandle listeners(final Class<?> manager, final Class<?> array) {
        try {
            return MethodHandles.privateLookupIn(manager, MethodHandles.lookup()).findVarHandle(manager, "listeners", array);
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException(e); // the class was compared with the one this is for
        }
    }

    /**
     * The memory of this thread, if it may be asked about what is going to be read. Then {@link #done} has to follow.
     *
     * @param channel   where the packet goes
     * @param buffer    the packet, its next byte is the first of the entity's number
     * @param own       the number of the player himself, whose data is never shared
     * @param listeners all who read packets: it is only known what GrimAC's own do with what they get
     * @param plugin    any class of GrimAC
     */
    public static @Nullable Reads about(final Object channel, final Object buffer, final int own, final Object[] listeners, final Class<?> plugin) {
        if (!SWITCH.on() || own == -1 || !(buffer instanceof final ByteBuf bytes) || !(channel instanceof final Channel to)) {
            return null;
        }
        final Listeners looked = Reads.listeners;
        if (!(looked != null && looked.array.refersTo(listeners) ? looked.known : look(listeners, plugin)) || !to.eventLoop().inEventLoop()) {
            return null;
        }
        int at = bytes.readerIndex();
        final int end = bytes.writerIndex();
        if (end - at > MAX_BYTES) {
            return null;
        }
        int id = 0;
        for (int shift = 0; ; shift += 7) {
            if (at == end || shift == 35) {
                return null; // broken, let it be found where it always was
            }
            final byte next = bytes.getByte(at++);
            id |= (next & 127) << shift;
            if (next >= 0) {
                break;
            }
        }
        if (id == own) {
            return null;
        }
        final Reads here = HERE.get();
        here.channel = to;
        here.buffer = bytes;
        here.id = id;
        here.behindId = at;
        return here;
    }

    private static boolean look(final Object[] listeners, final Class<?> plugin) {
        boolean known = true;
        for (final Object listener : listeners) {
            // an anonymous class is what PacketEvents puts around a simple listener, of whomever
            if (listener.getClass().getClassLoader() != plugin.getClassLoader() || listener.getClass().isAnonymousClass()) {
                known = false;
                LogUtils.getLogger().info("[Weft] {} listens to packets by means of GrimAC. So GrimAC reads them again for every player", listener.getClass().getName());
                break;
            }
        }
        Reads.listeners = new Listeners(new WeakReference<>(listeners), known);
        return known;
    }

    /** The number of the entity. */
    public int id() {
        return this.id;
    }

    /** The question is answered or was given up. */
    public void done() {
        this.channel = null;
        this.buffer = null;
    }

    /**
     * What was made of the same bytes before, or null. If there is something, the bytes count as read; if not, {@link #keep}
     * may follow when they have been read without an error.
     */
    public @Nullable Object find(final Class<?> type, final Object server, final Object client, final Object registries) {
        this.take(this.buffer.readerIndex(), type);
        final Kept found = this.kept[this.slot];
        if (found == null || !found.is(type, server, client, registries, this.bytes, this.length)) {
            return null;
        }
        this.use(found);
        return found.wrapper;
    }

    /** @param wrapper has what was read, and nobody else knows it */
    public void keep(final Class<?> type, final Object server, final Object client, final Object registries, final Object wrapper) {
        if (this.sweeping || (this.sweeping = later(this.channel.eventLoop(), this))) {
            this.kept[this.slot] = new Kept(type, server, client, registries, Arrays.copyOf(this.bytes, this.length), this.buffer.readerIndex() - this.start, this.channel, wrapper);
        }
    }

    /**
     * The bytes behind the number of the entity, if they have been read without an error before, by any thread; then they
     * count as read. If null, {@link #keepContent} may follow when they have been read without an error.
     */
    public byte @Nullable [] findContent(final Class<?> type, final Object server, final Object client, final Object registries) {
        this.take(this.behindId, type);
        final Content found = CONTENTS[this.slot];
        if (found == null || !found.is(type, server, client, registries, this.bytes, this.length)) {
            return null;
        }
        this.use(found);
        return found.bytes;
    }

    public void keepContent(final Class<?> type, final Object server, final Object client, final Object registries) {
        if (SWEEPING.compareAndSet(false, true) && !later(this.channel.eventLoop(), new ContentSweep(this.channel.eventLoop()))) {
            SWEEPING.set(false);
            return;
        }
        CONTENTS[this.slot] = new Content(type, server, client, registries, Arrays.copyOf(this.bytes, this.length), this.buffer.readerIndex() - this.start);
    }

    private void take(final int start, final Class<?> type) {
        this.start = start;
        this.length = this.buffer.writerIndex() - start;
        this.buffer.getBytes(start, this.bytes, 0, this.length);
        this.slot = (int) (hash(this.bytes, this.length) + type.hashCode() * 0x9E3779B97F4A7C15L >>> 40) & SIZE - 1;
    }

    private void use(final Content found) {
        found.age = 0;
        this.buffer.readerIndex(this.start + found.read);
    }

    /** Of all bytes: two players may differ in one of them, how worn a sword is. */
    static long hash(final byte[] bytes, final int length) {
        long a = length, b = 0L, c = 0L, d = 0L;
        int at = 0;
        for (; at <= length - 32; at += 32) {
            a = (a ^ (long) LONG.get(bytes, at)) * 0x9E3779B97F4A7C15L;
            b = (b ^ (long) LONG.get(bytes, at + 8)) * 0xC2B2AE3D27D4EB4FL;
            c = (c ^ (long) LONG.get(bytes, at + 16)) * 0x9E3779B97F4A7C15L;
            d = (d ^ (long) LONG.get(bytes, at + 24)) * 0xC2B2AE3D27D4EB4FL;
            a ^= a >>> 29;
            b ^= b >>> 29;
            c ^= c >>> 29;
            d ^= d >>> 29;
        }
        a += b * 31L + c * 961L + d * 29791L;
        for (; at <= length - 8; at += 8) {
            a = (a ^ (long) LONG.get(bytes, at)) * 0x9E3779B97F4A7C15L;
            a ^= a >>> 29;
        }
        for (; at < length; ++at) {
            a = (a ^ bytes[at]) * 0x9E3779B97F4A7C15L;
        }
        return a ^ a >>> 32;
    }

    private static boolean later(final EventLoop loop, final Runnable sweep) {
        try {
            loop.schedule(sweep, SWEEP_MILLIS, TimeUnit.MILLISECONDS);
            return true;
        } catch (final RejectedExecutionException e) {
            return false; // the server stops
        }
    }

    /** On the thread of this memory, again and again as long as there is something in it. */
    @Override
    public void run() {
        EventLoop loop = null;
        for (int i = 0; i < SIZE; ++i) {
            final Kept one = this.kept[i];
            if (one == null) {
                continue;
            }
            if (++one.age > OLD || !one.channel.isOpen()) {
                this.kept[i] = null;
            } else {
                loop = one.channel.eventLoop(); // the one of this thread
            }
        }
        this.sweeping = loop != null && later(loop, this);
        if (!this.sweeping) {
            Arrays.fill(this.kept, null);
        }
    }

    private record ContentSweep(EventLoop loop) implements Runnable {

        @Override
        public void run() {
            boolean left = false;
            for (int i = 0; i < SIZE; ++i) {
                final Content one = CONTENTS[i];
                if (one != null) {
                    if (++one.age > CONTENT_OLD) {
                        CONTENTS[i] = null;
                    } else {
                        left = true;
                    }
                }
            }
            if (!left || !later(this.loop, this)) {
                SWEEPING.set(false);
            }
        }
    }

    /** GrimAC has just been loaded, its classes are others now. */
    static void forget() {
        Arrays.fill(CONTENTS, null);
        listeners = null;
    }
}
