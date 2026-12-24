package weft.compat.protocollib;

import io.netty.channel.Channel;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import org.bukkit.entity.Player;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import weft.Switch;
import weft.compat.ClassSum;

/**
 * One ProtocolLib that a plugin class loader has loaded. ProtocolLib puts a proxy in the place of a connection's channel and
 * looks at every task that the server gives to the event loop, once for each player who gets a packet. Nearly all of that time
 * goes into finding out which type the packet has and whether anybody listens to it. The server knows the type when it sends a
 * packet to many players, so it asks once, with ProtocolLib's own table of listeners, and calls the listeners as ProtocolLib
 * does: for every player, on the same thread, at the same moment.
 *
 * <p>This depends on the inside of ProtocolLib. Only versions whose classes are known are treated this way.</p>
 */
public final class ProtocolLib {

    /** Off: every packet takes ProtocolLib's own way. */
    static final Switch SWITCH = Switch.of("protocollib", true);

    private static final Logger LOGGER = LoggerFactory.getLogger("Weft");
    private static final String PACKAGE = "com.comphenix.protocol.";
    private static final String PROXY = PACKAGE + "injector.netty.channel.NettyChannelProxy";
    private static final String WIRE_ENCODER = PACKAGE + "injector.netty.channel.WirePacketEncoder";

    /** The classes whose behaviour is relied on, in this order, and what {@link ClassSum} makes of them. */
    private static final String[] CLASSES = {
        "injector/netty/channel/NettyChannelInjector", "injector/netty/channel/NettyChannelProxy", "injector/netty/channel/NettyEventLoopProxy",
        "injector/netty/channel/WirePacketEncoder", "injector/netty/channel/ChannelProtocolUtil", "injector/netty/channel/InjectionFactory",
        "injector/PacketFilterManager", "injector/NetworkProcessor", "injector/collection/PacketListenerSet",
        "injector/collection/OutboundPacketListenerSet", "injector/packet/PacketRegistry", "concurrent/PacketTypeMultiMap",
        "concurrent/PacketTypeListenerSet", "events/PacketContainer", "events/PacketEvent", "events/NetworkMarker", "async/AsyncFilterManager"
    };
    private static final Map<String, String> KNOWN = Map.of("44fcdfb6377275b3", "5.4.0");

    // answers to the question who listens
    static final int NOBODY = 0;
    /** Only listeners that ProtocolLib calls on the thread that sends. */
    static final int ANY_THREAD = 1;
    /** ProtocolLib has to do it itself. */
    static final int OTHER = 2;

    static final Object UNKNOWN_TYPE = new Object();

    // Weft start - quiet
    /** @param listeners null if ProtocolLib has to call all of them */
    private record Quiet(Object manager, @Nullable weft.compat.quiet.QuietPackets listeners) {
    }

    @Nullable
    private volatile Quiet quiet; // of the last manager, there is only one unless ProtocolLib is reloaded

    /** Who knows when the listeners of this manager have nothing to do. */
    @Nullable
    weft.compat.quiet.QuietPackets quiet(final Object manager) {
        final Quiet quiet = this.quiet;
        return quiet != null && quiet.manager == manager ? quiet.listeners : this.newQuiet(manager);
    }

    @Nullable
    private synchronized weft.compat.quiet.QuietPackets newQuiet(final Object manager) { // several threads may be the first
        Quiet quiet = this.quiet;
        if (quiet == null || quiet.manager != manager) {
            this.quiet = quiet = new Quiet(manager, weft.compat.quiet.QuietPackets.of(manager));
        }
        return quiet.listeners;
    }
    // Weft end - quiet

    /** By the class of the proxy, so that it goes away with the plugin. Null for everything that is not a proxy of a known ProtocolLib. */
    private static final ClassValue<ProtocolLib> BY_PROXY = new ClassValue<>() {
        @Override
        protected ProtocolLib computeValue(final Class<?> type) {
            return SWITCH.enabled() && type.getName().equals(PROXY) ? load(type.getClassLoader()) : null;
        }
    };
    private static final ClassValue<Boolean> IS_WIRE_ENCODER = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            if (!type.getName().equals(WIRE_ENCODER)) {
                return false;
            }
            try {
                return BY_PROXY.get(Class.forName(PROXY, false, type.getClassLoader())) != null;
            } catch (final ClassNotFoundException e) {
                return false;
            }
        }
    };

    final Bridge calls;
    /** ProtocolLib's name for a bundle, of whatever is in it. */
    final Object bundleType;
    private final MethodHandle realOf;
    private final MethodHandle injectorOf;
    private final MethodHandle managerOf;
    private final MethodHandle markersOf;
    private final MethodHandle skippedOf;
    private final MethodHandle processedOf;
    private final MethodHandle processorOf;

    /**
     * Java keeps these at the server's packet classes, which outlive a ProtocolLib that is reloaded. So the values must not
     * hold it. As long as it is there, it holds its types itself.
     */
    private final ClassValue<WeakReference<Object>> types = new ClassValue<>() {
        @Override
        protected WeakReference<Object> computeValue(final Class<?> packet) {
            final Object type = BundlePacket.class.isAssignableFrom(packet) ? null : ProtocolLib.this.calls.typeOf(packet);
            return new WeakReference<>(type == null ? UNKNOWN_TYPE : type);
        }
    };

    private ProtocolLib(final ClassLoader loader) throws Throwable {
        final Class<?> proxy = Class.forName(PROXY, false, loader);
        final Class<?> injector = find(loader, "injector.netty.channel.NettyChannelInjector");
        final Class<?> manager = find(loader, "injector.ListenerManager");
        final Class<?> type = find(loader, "PacketType");
        final Class<?> protocol = find(loader, "PacketType$Protocol");
        final Class<?> sender = find(loader, "PacketType$Sender");
        final Class<?> container = find(loader, "events.PacketContainer");
        final Class<?> event = find(loader, "events.PacketEvent");
        final Class<?> marker = find(loader, "events.NetworkMarker");
        final Class<?> processor = find(loader, "injector.NetworkProcessor");
        final Class<?> side = find(loader, "events.ConnectionSide");
        final Class<?> filter = find(loader, "injector.PacketFilterManager");
        final Class<?> async = find(loader, "async.AsyncFilterManager");
        final MethodHandles.Lookup own = MethodHandles.lookup();
        final MethodHandles.Lookup inFilter = MethodHandles.privateLookupIn(filter, own);
        final MethodHandle outboundOf = inFilter.findGetter(filter, "outboundListeners", find(loader, "injector.collection.OutboundPacketListenerSet"));
        final MethodHandle asyncOf = inFilter.findGetter(filter, "asyncFilterManager", async);
        final MethodHandles.Lookup inProxy = MethodHandles.privateLookupIn(proxy, own);
        final MethodHandles.Lookup in = MethodHandles.privateLookupIn(injector, own);

        this.realOf = inProxy.findGetter(proxy, "delegate", Channel.class).asType(MethodType.methodType(Channel.class, Object.class));
        this.injectorOf = inProxy.findGetter(proxy, "injector", injector).asType(MethodType.methodType(Object.class, Object.class));
        this.managerOf = in.findGetter(injector, "listenerManager", manager).asType(MethodType.methodType(Object.class, Object.class));
        this.markersOf = in.findGetter(injector, "savedMarkers", Map.class).asType(MethodType.methodType(Map.class, Object.class));
        this.skippedOf = in.findGetter(injector, "skippedPackets", Set.class).asType(MethodType.methodType(Set.class, Object.class));
        this.processedOf = in.findGetter(injector, "processedPackets", ThreadLocal.class).asType(MethodType.methodType(ThreadLocal.class, Object.class));
        this.processorOf = in.findGetter(injector, "networkProcessor", processor).asType(MethodType.methodType(Object.class, Object.class));

        final Object play = constant(protocol, "PLAY");
        final MethodHandle protocolOf = in.findVirtual(injector, "getCurrentProtocol", MethodType.methodType(protocol, sender));
        final List<Object> data = List.of(
            generic(in.findVirtual(manager, "hasOutboundListener", MethodType.methodType(boolean.class, type))),
            generic(in.findVirtual(manager, "hasMainThreadListener", MethodType.methodType(boolean.class, type))),
            generic(in.findConstructor(container, MethodType.methodType(void.class, type, Object.class))),
            generic(in.findGetter(injector, "player", Player.class)),
            generic(in.findStatic(event, "fromServer", MethodType.methodType(event, Object.class, container, marker, Player.class))),
            generic(in.findVirtual(manager, "invokeOutboundPacketListeners", MethodType.methodType(void.class, event))),
            generic(in.findVirtual(event, "isCancelled", MethodType.methodType(boolean.class))),
            generic(in.findVirtual(event, "getPacket", MethodType.methodType(container))),
            generic(in.findVirtual(container, "getHandle", MethodType.methodType(Object.class))),
            generic(in.findStatic(marker, "getNetworkMarker", MethodType.methodType(marker, event))),
            generic(in.findVirtual(processor, "invokePostEvent", MethodType.methodType(void.class, event, marker))),
            in.findStatic(find(loader, "injector.packet.PacketRegistry"), "getPacketType", MethodType.methodType(type, protocol, Class.class))
                .asType(MethodType.methodType(Object.class, Object.class, Class.class)),
            generic(in.findVirtual(injector, "processOutbound", MethodType.methodType(Object.class, Object.class))),
            generic(MethodHandles.insertArguments(protocolOf, 1, constant(sender, "SERVER"))),
            generic(in.findConstructor(marker, MethodType.methodType(void.class, side, type))),
            constant(side, "SERVER_SIDE"),
            generic(in.findStatic(marker, "hasPostListeners", MethodType.methodType(boolean.class, marker))),
            generic(in.findStatic(marker, "readScheduledPackets", MethodType.methodType(java.util.Deque.class, marker))),
            outboundOf.asType(outboundOf.type().erase()),
            generic(in.findVirtual(find(loader, "injector.collection.PacketListenerSet"), "invoke", MethodType.methodType(void.class, event))),
            asyncOf.asType(asyncOf.type().erase()),
            generic(in.findVirtual(async, "hasAsynchronousListeners", MethodType.methodType(boolean.class, event))),
            play
        );
        final byte[] template;
        try (InputStream in2 = ProtocolLib.class.getResourceAsStream("Calls.class")) {
            template = in2.readAllBytes();
        }
        this.calls = (Bridge) own.defineHiddenClassWithClassData(template, data, true).lookupClass().getDeclaredConstructor().newInstance();
        this.bundleType = this.calls.typeOf(ClientboundBundlePacket.class);
    }

    private static Class<?> find(final ClassLoader loader, final String name) throws ClassNotFoundException {
        return Class.forName(PACKAGE + name, true, loader);
    }

    private static Object constant(final Class<?> type, final String name) {
        for (final Object constant : type.getEnumConstants()) {
            if (((Enum<?>) constant).name().equals(name)) {
                return constant;
            }
        }
        throw new IllegalStateException(type + " has no " + name);
    }

    /** The same with Object in the place of every class. */
    private static MethodHandle generic(final MethodHandle handle) {
        return handle.asType(handle.type().erase());
    }

    @Nullable
    private static ProtocolLib load(final ClassLoader loader) {
        try {
            final List<String> sums = new ArrayList<>();
            for (final String name : CLASSES) {
                try (InputStream in = loader.getResourceAsStream(PACKAGE.replace('.', '/') + name + ".class")) {
                    sums.add(in == null ? "missing" : ClassSum.of(in.readAllBytes()));
                }
            }
            final String version = KNOWN.get(ClassSum.of(sums.toArray(new String[0])));
            if (version == null) {
                LOGGER.info("This ProtocolLib is not one that Weft knows {}: it looks at every packet for every player, as on Paper. Its classes are {}", KNOWN.values(), sums);
                return null;
            }
            final ProtocolLib library = new ProtocolLib(loader);
            LOGGER.info("ProtocolLib {}: asked once for each packet that goes to many players", version);
            return library;
        } catch (final Throwable e) {
            LOGGER.warn("ProtocolLib looks at every packet for every player, as on Paper", e);
            return null;
        }
    }

    /** Whether this handler does nothing to packets: it only makes bytes of {@code WirePacket}s, which plugins write themselves. */
    public static boolean isWireEncoder(final Class<?> handler) {
        return IS_WIRE_ENCODER.get(handler);
    }

    /** @return null if {@code seen} is not a proxy that a known ProtocolLib has put around {@code real} */
    @Nullable
    static Injection injection(final Channel seen, final Channel real) {
        final ProtocolLib library = BY_PROXY.get(seen.getClass());
        if (library == null) {
            return null;
        }
        try {
            if ((Channel) library.realOf.invokeExact((Object) seen) != real) {
                return null;
            }
            final Object injector = (Object) library.injectorOf.invokeExact((Object) seen);
            @SuppressWarnings("unchecked") final ThreadLocal<Boolean> processed = (ThreadLocal<Boolean>) (ThreadLocal<?>) library.processedOf.invokeExact(injector);
            return new Injection(library, seen, real, injector, (Object) library.managerOf.invokeExact(injector), (Object) library.processorOf.invokeExact(injector),
                (Map<?, ?>) library.markersOf.invokeExact(injector), (Set<?>) library.skippedOf.invokeExact(injector), processed);
        } catch (final Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    /** ProtocolLib's name for a packet of the play phase. */
    Object type(final Class<?> packet) {
        final Object type = this.types.get(packet).get();
        return type == null ? UNKNOWN_TYPE : type;
    }

    /** Who listens to a bundle or to something in it. */
    int whoListens(final Object manager, final ClientboundBundlePacket bundle) {
        if (this.calls.hasOutboundListener(manager, this.bundleType)) {
            return OTHER;
        }
        boolean any = false;
        for (final Packet<?> part : bundle.subPackets()) {
            if (this.whoListens(manager, this.type(part.getClass())) != NOBODY) {
                return OTHER;
            }
            any = true;
        }
        // ProtocolLib throws an empty one away
        return any && !this.calls.hasAsyncListener(manager, this.bundleType, bundle) ? NOBODY : OTHER;
    }

    /** Who listens to it at this moment. */
    int whoListens(final Object manager, final Object type) {
        if (type == UNKNOWN_TYPE) {
            return OTHER;
        }
        if (!this.calls.hasOutboundListener(manager, type)) {
            return NOBODY;
        }
        return this.calls.hasMainThreadListener(manager, type) ? OTHER : ANY_THREAD;
    }
}
