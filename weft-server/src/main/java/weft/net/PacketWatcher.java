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

    /** @param packet the number of the kind of packet, as this handler sees it */
    int weft$look(int packet);

    boolean weft$isHis(int entity);

    /** A packet was not given to it. For what it counts. */
    void weft$missed();

    /** {@link weft.Weft#VERIFY}: does everything that it would have done with this packet, on a copy. Null if that was nothing, otherwise what it was. */
    default String weft$prove(final io.netty.channel.ChannelHandlerContext context, final io.netty.buffer.ByteBuf copy) {
        return null;
    }
}
