package weft.net;

import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandler;
import io.netty.channel.ChannelPromise;
import java.lang.annotation.Annotation;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import org.slf4j.LoggerFactory;

/** What Netty knows about the handlers of a pipeline and does not tell. */
final class Handlers {

    /** For benchmarks only: names of handlers to go past although they would see less than before. */
    private static final Set<String> IGNORED = Set.copyOf(List.of(System.getProperty("weft.net.ignoreHandlers", "").split(",")));

    /**
     * Whether Netty calls {@code write} of handlers of this class at all. A handler that inherits it from Netty's adapters
     * is skipped, like one that only listens to incoming data.
     */
    private static final ClassValue<Boolean> SEES_WRITES = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            if (!ChannelOutboundHandler.class.isAssignableFrom(type)) {
                return false;
            }
            try {
                for (final Annotation annotation : type.getMethod("write", ChannelHandlerContext.class, Object.class, ChannelPromise.class).getAnnotations()) {
                    if (annotation.annotationType().getName().equals("io.netty.channel.ChannelHandlerMask$Skip")) {
                        return false;
                    }
                }
            } catch (final ReflectiveOperationException | LinkageError e) {
                return true;
            }
            return true;
        }
    };

    private static final MethodHandle NEXT = neighbour("next");
    private static final MethodHandle PREVIOUS = neighbour("prev");

    private Handlers() {
    }

    @Nullable
    private static MethodHandle neighbour(final String field) {
        try {
            final Class<?> type = Class.forName("io.netty.channel.AbstractChannelHandlerContext");
            return MethodHandles.privateLookupIn(type, MethodHandles.lookup()).findGetter(type, field, type)
                .asType(MethodType.methodType(ChannelHandlerContext.class, ChannelHandlerContext.class));
        } catch (final ReflectiveOperationException e) {
            LoggerFactory.getLogger(Handlers.class).warn("This Netty is not the one Weft knows, the fast paths for packets are off", e);
            return null;
        }
    }

    /** Whether {@link #next} and {@link #previous} work. */
    static boolean areKnown() {
        return NEXT != null && PREVIOUS != null;
    }

    /** One step away from the socket. The last one is Netty's own, after it comes null. */
    @Nullable
    static ChannelHandlerContext next(final ChannelHandlerContext context) {
        try {
            return (ChannelHandlerContext) NEXT.invokeExact(context);
        } catch (final Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    /** One step towards the socket. The last one is Netty's own, after it comes null. */
    @Nullable
    static ChannelHandlerContext previous(final ChannelHandlerContext context) {
        try {
            return (ChannelHandlerContext) PREVIOUS.invokeExact(context);
        } catch (final Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    static boolean seesWrites(final ChannelHandler handler) {
        return SEES_WRITES.get(handler.getClass());
    }

    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();

    /** Tells the owner of the server once for each kind of handler why sending is as expensive as in Paper. */
    static void reportWire(final ChannelHandlerContext context) {
        final String type = context.handler().getClass().getName();
        if (!REPORTED.contains(type) && REPORTED.add(type)) {
            LoggerFactory.getLogger(Handlers.class).info("[weft-net] The handler {} ({}) sits next to the socket, so it is given every packet on its own. "
                + "If it can take several packets in one buffer, -Dweft.net.streamHandlers={} makes sending cheaper.", context.name(), type, context.name());
        }
    }

    static boolean isIgnored(final String name) {
        return IGNORED.contains(name);
    }
}
