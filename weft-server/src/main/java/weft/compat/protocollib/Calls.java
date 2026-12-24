package weft.compat.protocollib;

import java.lang.constant.ConstantDescs;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.List;

/**
 * A template: {@link ProtocolLib} defines a hidden class from it with the handles of one ProtocolLib. Handles in static
 * final fields are constants for the JIT, so these calls cost the same as if they were written against ProtocolLib.
 */
final class Calls extends Bridge {

    private static final MethodHandle HAS_OUTBOUND;
    private static final MethodHandle HAS_MAIN_THREAD;
    private static final MethodHandle NEW_CONTAINER;
    private static final MethodHandle PLAYER;
    private static final MethodHandle NEW_EVENT;
    private static final MethodHandle INVOKE;
    private static final MethodHandle CANCELLED;
    private static final MethodHandle CONTAINER;
    private static final MethodHandle HANDLE;
    private static final MethodHandle MARKER;
    private static final MethodHandle SENT;
    private static final MethodHandle TYPE;
    private static final MethodHandle PROCESS;
    private static final MethodHandle PROTOCOL;
    private static final MethodHandle NEW_MARKER;
    private static final Object SERVER_SIDE;
    private static final MethodHandle HAS_POST;
    private static final MethodHandle SCHEDULED;
    private static final MethodHandle OUTBOUND;
    private static final MethodHandle INVOKE_PART;
    private static final MethodHandle ASYNC;
    private static final MethodHandle HAS_ASYNC;
    private static final Object PLAY;

    static {
        try {
            @SuppressWarnings("unchecked") final List<Object> data = MethodHandles.classData(MethodHandles.lookup(), ConstantDescs.DEFAULT_NAME, List.class);
            int i = 0;
            HAS_OUTBOUND = (MethodHandle) data.get(i++);
            HAS_MAIN_THREAD = (MethodHandle) data.get(i++);
            NEW_CONTAINER = (MethodHandle) data.get(i++);
            PLAYER = (MethodHandle) data.get(i++);
            NEW_EVENT = (MethodHandle) data.get(i++);
            INVOKE = (MethodHandle) data.get(i++);
            CANCELLED = (MethodHandle) data.get(i++);
            CONTAINER = (MethodHandle) data.get(i++);
            HANDLE = (MethodHandle) data.get(i++);
            MARKER = (MethodHandle) data.get(i++);
            SENT = (MethodHandle) data.get(i++);
            TYPE = (MethodHandle) data.get(i++);
            PROCESS = (MethodHandle) data.get(i++);
            PROTOCOL = (MethodHandle) data.get(i++);
            NEW_MARKER = (MethodHandle) data.get(i++);
            SERVER_SIDE = data.get(i++);
            HAS_POST = (MethodHandle) data.get(i++);
            SCHEDULED = (MethodHandle) data.get(i++);
            OUTBOUND = (MethodHandle) data.get(i++);
            INVOKE_PART = (MethodHandle) data.get(i++);
            ASYNC = (MethodHandle) data.get(i++);
            HAS_ASYNC = (MethodHandle) data.get(i++);
            PLAY = data.get(i++);
        } catch (final IllegalAccessException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    Calls() {
    }

    /** Whatever ProtocolLib throws goes on to the caller, as if the server had called it. */
    @SuppressWarnings("unchecked")
    private static <E extends Throwable> RuntimeException pass(final Throwable e) throws E {
        throw (E) e;
    }

    @Override
    boolean hasOutboundListener(final Object manager, final Object type) {
        try {
            return (boolean) HAS_OUTBOUND.invokeExact(manager, type);
        } catch (final Throwable e) {
            throw Calls.<RuntimeException>pass(e);
        }
    }

    @Override
    boolean hasMainThreadListener(final Object manager, final Object type) {
        try {
            return (boolean) HAS_MAIN_THREAD.invokeExact(manager, type);
        } catch (final Throwable e) {
            throw Calls.<RuntimeException>pass(e);
        }
    }

    @Override
    Object callListeners(final Object injector, final Object manager, final Object type, final Object packet) {
        try {
            final Object container = (Object) NEW_CONTAINER.invokeExact(type, packet);
            final Object player = (Object) PLAYER.invokeExact(injector);
            final Object event = (Object) NEW_EVENT.invokeExact(injector, container, (Object) null, player);
            INVOKE.invokeExact(manager, event);
            return event;
        } catch (final Throwable e) {
            throw Calls.<RuntimeException>pass(e);
        }
    }

    @Override
    Object callPart(final Object injector, final Object manager, final Object type, final Object packet, final Object marker) {
        try {
            final Object container = (Object) NEW_CONTAINER.invokeExact(type, packet);
            final Object player = (Object) PLAYER.invokeExact(injector);
            final Object listeners = (Object) OUTBOUND.invokeExact(manager);
            final Object event = (Object) NEW_EVENT.invokeExact(listeners, container, marker, player);
            INVOKE_PART.invokeExact(listeners, event);
            return event;
        } catch (final Throwable e) {
            throw Calls.<RuntimeException>pass(e);
        }
    }

    @Override
    Object event(final Object injector, final Object type, final Object packet, final Object marker) {
        try {
            final Object container = (Object) NEW_CONTAINER.invokeExact(type, packet);
            final Object player = (Object) PLAYER.invokeExact(injector);
            return (Object) NEW_EVENT.invokeExact(injector, container, marker, player);
        } catch (final Throwable e) {
            throw Calls.<RuntimeException>pass(e);
        }
    }

    @Override
    Object newMarker(final Object type) {
        try {
            return (Object) NEW_MARKER.invokeExact(SERVER_SIDE, type);
        } catch (final Throwable e) {
            throw Calls.<RuntimeException>pass(e);
        }
    }

    @Override
    boolean isMarked(final Object marker) {
        try {
            final Object scheduled = (Object) SCHEDULED.invokeExact(marker);
            return (boolean) HAS_POST.invokeExact(marker) || scheduled != null && !((java.util.Deque<?>) scheduled).isEmpty();
        } catch (final Throwable e) {
            throw Calls.<RuntimeException>pass(e);
        }
    }

    @Override
    boolean hasAsyncListener(final Object manager, final Object type, final Object packet) {
        try {
            final Object container = (Object) NEW_CONTAINER.invokeExact(type, packet);
            final Object event = (Object) NEW_EVENT.invokeExact((Object) this, container, (Object) null, (Object) null);
            return (boolean) HAS_ASYNC.invokeExact((Object) ASYNC.invokeExact(manager), event);
        } catch (final Throwable e) {
            throw Calls.<RuntimeException>pass(e);
        }
    }

    @Override
    Object packetOf(final Object event) {
        try {
            final Object packet = (Object) HANDLE.invokeExact((Object) CONTAINER.invokeExact(event));
            return (boolean) CANCELLED.invokeExact(event) ? null : packet;
        } catch (final Throwable e) {
            throw Calls.<RuntimeException>pass(e);
        }
    }

    @Override
    Object markerOf(final Object event) {
        try {
            return (Object) MARKER.invokeExact(event);
        } catch (final Throwable e) {
            throw Calls.<RuntimeException>pass(e);
        }
    }

    @Override
    void sent(final Object processor, final Object event, final Object marker) {
        try {
            SENT.invokeExact(processor, event, marker);
        } catch (final Throwable e) {
            throw Calls.<RuntimeException>pass(e);
        }
    }

    @Override
    Object typeOf(final Class<?> packet) {
        try {
            return (Object) TYPE.invokeExact(PLAY, packet);
        } catch (final Throwable e) {
            throw Calls.<RuntimeException>pass(e);
        }
    }

    @Override
    Object processOutbound(final Object injector, final Object task) {
        try {
            return (Object) PROCESS.invokeExact(injector, task);
        } catch (final Throwable e) {
            throw Calls.<RuntimeException>pass(e);
        }
    }

    @Override
    boolean isPlaying(final Object injector) {
        try {
            return (Object) PROTOCOL.invokeExact(injector) == PLAY;
        } catch (final Throwable e) {
            throw Calls.<RuntimeException>pass(e);
        }
    }
}
