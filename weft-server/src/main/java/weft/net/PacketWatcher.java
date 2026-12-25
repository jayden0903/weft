package weft.net;

/**
 * A handler between the encoder and the compressor that knows beforehand which packets it would hand on as they are, without doing
 * anything else. Handlers of known plugins are given this when their classes are loaded, see {@link weft.compat.ClassPatches}.
 *
 * <p>On the event loop of the connection only. An answer holds for the packet that is written next: another packet may change it.</p>
 */
public interface PacketWatcher {

    /** It may do anything: the packet has to go through it. */
    int ACTS = 0;
    /** It would hand on the packet as it is. */
    int IGNORES = 1;
    /** The same, unless the packet is about an entity for which {@link #weft$isHis} is true. Its number comes first in the packet. */
    int ASKS = 2;
    /** It would do something of its own and most likely hand on the packet as it is: {@link #weft$do} or {@link #weft$give} does the first of these. */
    int DOES = 3;

    /** From the two: nothing has been done, the packet has to go through it. */
    int CANNOT = 0;
    /** It is done. */
    int DONE = 1;
    /** It is done, and packets may have been written meanwhile, which come before this one. */
    int WROTE = 2;
    /** It is done, and the packet is not to be handed on as it was: what is in the buffer now is, or nothing if that is empty. */
    int CHANGED = 3;

    /** @param packet the number of the kind of packet, as this handler sees it */
    int weft$look(int packet);

    boolean weft$isHis(int entity);

    /**
     * After {@link #DOES}, at the moment the packet would come to it: does what it would do before it hands on the packet, if the bytes are enough for that.
     *
     * @param packet its number, which is what {@code bytes} starts with at {@code from}
     */
    default int weft$do(final io.netty.channel.ChannelHandlerContext context, final int packet, final byte[] bytes, final int from, final int to) {
        return CANNOT;
    }

    /**
     * The same with a buffer, if {@link #weft$do} cannot do it. Afterwards the buffer is as it was, unless this returns {@link #CHANGED}.
     *
     * @param promise of this packet. Whoever adds a listener to it is told when the packet has been written
     */
    default int weft$give(final io.netty.channel.ChannelHandlerContext context, final io.netty.buffer.ByteBuf packet, final io.netty.channel.ChannelPromise promise) throws Exception {
        return CANNOT;
    }

    /**
     * These packets come next, if nothing else is written before them. Nothing may happen because of it: it is only there to look at what will be needed for them,
     * so that it has come from the main memory by then.
     *
     * @param packets  the number of the kind of each
     * @param entities the number that each of them starts with. Free to be changed
     */
    default void weft$ahead(final int[] packets, final int[] entities, final int count) {
    }

    /** A packet was not given to it. For what it counts. */
    void weft$missed();

    /** {@link weft.Weft#VERIFY}: does everything that it would have done with this packet, on a copy. Null if that was nothing, otherwise what it was. */
    default String weft$prove(final io.netty.channel.ChannelHandlerContext context, final io.netty.buffer.ByteBuf copy) {
        return null;
    }
}
