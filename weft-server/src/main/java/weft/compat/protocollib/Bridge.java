package weft.compat.protocollib;

/** What Weft calls in ProtocolLib. {@link Calls} is the only implementation, one hidden class of it for each ProtocolLib that is loaded. */
abstract class Bridge {

    /** {@code ListenerManager.hasOutboundListener} */
    abstract boolean hasOutboundListener(Object manager, Object type);

    /** {@code ListenerManager.hasMainThreadListener} */
    abstract boolean hasMainThreadListener(Object manager, Object type);

    /** What {@code NettyChannelInjector.processOutbound} does for a packet without a marker once it knows that somebody listens. Returns the event. */
    abstract Object callListeners(Object injector, Object manager, Object type, Object packet);

    /**
     * What ProtocolLib does for one packet of a bundle to whose type somebody listens. Returns the event.
     *
     * @param marker the one of the bundle
     */
    abstract Object callPart(Object injector, Object manager, Object type, Object packet, Object marker);

    /** The event of a packet without calling anybody. */
    abstract Object event(Object injector, Object type, Object packet, Object marker);

    /** {@code PacketEvent.getNetworkMarker} of an event that has none yet. */
    abstract Object newMarker(Object type);

    /** Whether something has to happen after the packet was sent. */
    abstract boolean isMarked(Object marker);

    /** {@code AsyncFilterManager.hasAsynchronousListeners} */
    abstract boolean hasAsyncListener(Object manager, Object type, Object packet);

    /** Null if the packet is not to be sent. */
    abstract Object packetOf(Object event);

    /** {@code NetworkMarker.getNetworkMarker} */
    abstract Object markerOf(Object event);

    /** {@code NetworkProcessor.invokePostEvent} */
    abstract void sent(Object processor, Object event, Object marker);

    /** {@code PacketRegistry.getPacketType} for the play phase */
    abstract Object typeOf(Class<?> packet);

    /** {@code NettyChannelInjector.processOutbound} itself, to compare. */
    abstract Object processOutbound(Object injector, Object task);

    /** {@code NettyChannelInjector.getCurrentProtocol} for outgoing packets, to compare. */
    abstract boolean isPlaying(Object injector);
}
