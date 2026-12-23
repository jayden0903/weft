package weft.net;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelOutboundHandler;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.packs.repository.KnownPack;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * Keeps the registry and tag data that a client gets in the configuration phase, for the next clients that ask for the
 * same. Every client gets its own packets and lists, but the values in them are shared. A plugin that changes them in a
 * packet would change them for everyone, so this is only used for connections that no plugin has a handler in.
 *
 * <p>Main thread only, except {@link #invalidate()}.</p>
 */
public final class RegistryCache {

    public static final Switch SWITCH = Switch.of("join.registryCache", true);

    /** A plugin that changes a registered object by reflection does not call {@link #invalidate()}. */
    private static final int MAX_AGE = 20;
    /** For benchmarks only: names of handlers that may see shared values. */
    private static final Set<String> IGNORED = Set.copyOf(List.of(System.getProperty("weft.net.ignoreHandlers", "").split(",")));

    private static final AtomicInteger VERSION = new AtomicInteger();
    private static RegistryCache last;

    private final LayeredRegistryAccess<RegistryLayer> registries;
    private final Set<KnownPack> packs;
    private final int version = VERSION.get(); // read before the data
    private final int tick = MinecraftServer.currentTick;
    private final List<Packet<?>> packets = new ArrayList<>();

    private RegistryCache(final LayeredRegistryAccess<RegistryLayer> registries, final Set<KnownPack> packs) {
        this.registries = registries;
        this.packs = packs;
    }

    /** To be called after every change of a registry or its tags. */
    public static void invalidate() {
        VERSION.incrementAndGet();
    }

    /** Another number after every change of a registry or its tags. */
    public static int version() {
        return VERSION.get();
    }

    /** Whether everything that sees outgoing packets of this connection comes with the server. */
    public static boolean isStock(final Connection connection) {
        final Channel channel = connection.channel;
        if (!isOwn(connection.getClass()) || !StockPipeline.isStockChannel(channel)) {
            return false; // plugins replace these to see the packets, like ProtocolLib the channel
        }
        for (final Map.Entry<String, ChannelHandler> entry : channel.pipeline()) {
            if (entry.getValue() instanceof ChannelOutboundHandler handler && !isOwn(handler.getClass()) && !IGNORED.contains(entry.getKey())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isOwn(final Class<?> type) {
        final ClassLoader loader = type.getClassLoader();
        return loader == Connection.class.getClassLoader() || loader == Channel.class.getClassLoader();
    }

    /** @param original Paper's code, which sends the packets for these packs to the given consumer */
    public static void send(final LayeredRegistryAccess<RegistryLayer> registries, final Set<KnownPack> packs, final Consumer<Consumer<Packet<?>>> original, final Consumer<Packet<?>> sender) {
        RegistryCache cache = last;
        if (cache == null || cache.registries != registries || cache.version != VERSION.get() || MinecraftServer.currentTick - cache.tick >= MAX_AGE || !cache.packs.equals(packs)) {
            cache = new RegistryCache(registries, packs);
            original.accept(cache.packets::add);
            last = cache;
        } else if (Weft.VERIFY) {
            cache.verify(original);
        }
        for (final Packet<?> packet : cache.packets) {
            sender.accept(copy(packet));
        }
    }

    private static Packet<?> copy(final Packet<?> packet) {
        return switch (packet) {
            case ClientboundRegistryDataPacket data -> new ClientboundRegistryDataPacket(data.registry(), new ArrayList<>(data.entries()));
            case ClientboundUpdateTagsPacket tags -> new ClientboundUpdateTagsPacket(new HashMap<>(tags.getTags()));
            default -> throw new IllegalStateException("Not a registry packet: " + packet);
        };
    }

    private void verify(final Consumer<Consumer<Packet<?>>> original) {
        final List<Packet<?>> expected = new ArrayList<>();
        original.accept(expected::add);
        boolean same = expected.size() == this.packets.size();
        for (int i = 0; same && i < expected.size(); ++i) {
            final Packet<?> packet = copy(this.packets.get(i));
            if (expected.get(i) instanceof ClientboundUpdateTagsPacket a && packet instanceof ClientboundUpdateTagsPacket b) {
                same = a.getTags().keySet().equals(b.getTags().keySet())
                    && a.getTags().entrySet().stream().allMatch(entry -> entry.getValue().weft$tags().equals(b.getTags().get(entry.getKey()).weft$tags()));
            } else {
                same = expected.get(i).equals(packet);
            }
        }
        Verify.check("registrycache", same, () -> "registry data for " + this.packs + " from tick " + this.tick);
    }
}
