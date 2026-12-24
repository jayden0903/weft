package weft.compat.quiet;

import java.io.InputStream;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.annotation.Nullable;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.world.entity.Entity;
import org.bukkit.plugin.Plugin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import weft.Switch;
import weft.compat.ClassSum;

/**
 * Answers for the listeners of one ProtocolLib. A listener that waits for packets about the few entities of its plugin is
 * called for every packet about any entity, once for each player who gets it, and returns. If the code of all listeners of a
 * type of packet is known ({@link ReadListeners}), one question for all players is enough to know that.
 *
 * <p>One listener that nobody has read, and all of them are called as always. Everything that is read here changes only on
 * the server thread or may be read by any thread, besides ProtocolLib's own table of types, which its threads read the same way.</p>
 */
public final class QuietPackets {

    private static final Switch SWITCH = Switch.of("quiet.packets", true);
    private static final Logger LOGGER = LoggerFactory.getLogger("Weft");
    private static final String PACKAGE = "com.comphenix.protocol.";

    /** The last one, for the report. */
    private static WeakReference<QuietPackets> latest = new WeakReference<>(null);

    /** Those classes that are relied on here and not in {@link weft.compat.protocollib.ProtocolLib}, which knows the version. */
    private static final Map<String, String> SUMS = Map.of(
        "concurrent/SortedCopyOnWriteSet", "a8fdb7517e08b7cc", "concurrent/SortedCopyOnWriteSet$Entry", "100e8f7c8bd8c281",
        "timing/TimingTrackerManager", "9df450ba4f0ae4f9", "async/PacketProcessingQueue", "3ce925c2d61d97ea",
        "events/PacketAdapter", "cbc3a2321fb3cdb2", "events/AbstractStructure", "f2799670bdcd5b84", "injector/EntityUtilities", "3f055c70a25e96c5"
    );

    /** What is known about those who listen to one type of packet. */
    private static final class Slot {
        @Nullable
        volatile Known known;
        // only to be shown, an update that is lost does not matter
        long called; // for so many players
        long left; // out for so many players
    }

    /**
     * @param array      of ProtocolLib. Every change makes another one, so nothing has to be looked at again as long as it is the same.
     *                   Weak, as nobody asks here any more once the last listener is gone, and its plugin has to go then
     * @param conditions null if one of the listeners is unknown
     */
    private record Known(WeakReference<Object[]> array, @Nullable ReadListeners.Condition[] conditions, List<String> names, List<String> unknown) {
    }

    public final Object manager;
    private final Map<?, ?> listeners; // by type
    private final Map<?, ?> asynchronous; // the same for handlers that hold a packet back until they are done with it
    private final AtomicBoolean timings; // whether an admin measures the listeners
    private final Class<?> packetAdapter;
    private final Method getPlugin;
    private final VarHandle array;
    private final VarHandle element;
    private final Map<Object, Slot> slots = new ConcurrentHashMap<>();

    private QuietPackets(final Object manager) throws ReflectiveOperationException {
        final ClassLoader loader = manager.getClass().getClassLoader();
        this.manager = manager;
        final Object outbound = get(manager.getClass(), "outboundListeners", manager);
        final Class<?> listenerSet = Class.forName(PACKAGE + "injector.collection.PacketListenerSet", true, loader);
        final Class<?> multiMap = Class.forName(PACKAGE + "concurrent.PacketTypeMultiMap", true, loader);
        this.listeners = (Map<?, ?>) get(multiMap, "typeMap", get(listenerSet, "map", outbound));
        final Object queue = get(Class.forName(PACKAGE + "async.AsyncFilterManager", true, loader), "serverProcessingQueue", get(manager.getClass(), "asyncFilterManager", manager));
        this.asynchronous = (Map<?, ?>) get(multiMap, "typeMap", get(queue.getClass(), "map", queue));
        this.timings = (AtomicBoolean) get(Class.forName(PACKAGE + "timing.TimingTrackerManager", true, loader), "IS_TRACKING", null);
        this.packetAdapter = Class.forName(PACKAGE + "events.PacketAdapter", true, loader);
        this.getPlugin = Class.forName(PACKAGE + "events.PacketListener", true, loader).getMethod("getPlugin");
        final Class<?> set = Class.forName(PACKAGE + "concurrent.SortedCopyOnWriteSet", true, loader);
        final Class<?> entry = Class.forName(PACKAGE + "concurrent.SortedCopyOnWriteSet$Entry", true, loader);
        final MethodHandles.Lookup own = MethodHandles.lookup();
        this.array = MethodHandles.privateLookupIn(set, own).findVarHandle(set, "array", entry.arrayType());
        this.element = MethodHandles.privateLookupIn(entry, own).findVarHandle(entry, "element", Object.class);
    }

    private static Object get(final Class<?> owner, final String name, @Nullable final Object of) throws ReflectiveOperationException {
        final Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(of);
    }

    /** @return null if this ProtocolLib has other classes than the ones that were read */
    @Nullable
    public static QuietPackets of(final Object manager) {
        try { // also while the switch is off: /weft plugins counts
            for (final Map.Entry<String, String> known : SUMS.entrySet()) {
                try (InputStream in = manager.getClass().getClassLoader().getResourceAsStream(PACKAGE.replace('.', '/') + known.getKey() + ".class")) {
                    final String sum = in == null ? "missing" : ClassSum.of(in.readAllBytes());
                    if (!sum.equals(known.getValue())) {
                        LOGGER.info("ProtocolLib calls every listener for every player, as on Paper: its class {} is not one that Weft knows ({})", known.getKey(), sum);
                        return null;
                    }
                }
            }
            final QuietPackets found = new QuietPackets(manager);
            latest = new WeakReference<>(found);
            return found;
        } catch (final Exception e) {
            LOGGER.warn("ProtocolLib calls every listener for every player, as on Paper", e);
            return null;
        }
    }

    @Nullable
    static QuietPackets latest() {
        return latest.get();
    }

    @Nullable
    private Slot slot(final Object type) {
        final Slot slot = this.slots.get(type);
        final Object set = this.listeners.get(type);
        if (set == null) {
            if (slot != null) {
                slot.known = null;
            }
            return null;
        }
        final Object[] array = (Object[]) this.array.getVolatile(set);
        if (slot != null) {
            final Known known = slot.known;
            if (known != null && known.array.refersTo(array)) {
                return slot;
            }
        }
        final Slot found = slot != null ? slot : this.slots.computeIfAbsent(type, key -> new Slot());
        found.known = this.look(array);
        return found;
    }

    private Known look(final Object[] array) {
        final ReadListeners.Condition[] conditions = new ReadListeners.Condition[array.length];
        final List<String> names = new ArrayList<>();
        final List<String> unknown = new ArrayList<>();
        for (int i = 0; i < array.length; ++i) {
            final Object listener = this.element.get(array[i]);
            conditions[i] = ReadListeners.ofPacketListener(listener, this.packetAdapter);
            final String name = pluginOf(listener) + " (" + listener.getClass().getName() + ")";
            names.add(name);
            if (conditions[i] == null) {
                unknown.add(name);
            }
        }
        return new Known(new WeakReference<>(array), unknown.isEmpty() ? conditions : null, List.copyOf(names), List.copyOf(unknown));
    }

    /** Asks through ProtocolLib's interface: looking for a method in the class of a listener fails if that mentions a plugin that is not installed. */
    private String pluginOf(final Object listener) {
        try {
            return ((Plugin) this.getPlugin.invoke(listener)).getName();
        } catch (final ReflectiveOperationException | RuntimeException e) {
            return "?";
        }
    }

    /** The number of the entity that ProtocolLib's listeners find in this packet, -1 for packets that nobody has looked at. */
    public static int entityId(final Packet<?> packet) {
        if (packet.getClass() == ClientboundSetEntityDataPacket.class) {
            return ((ClientboundSetEntityDataPacket) packet).id();
        }
        if (packet.getClass() == ClientboundSetEquipmentPacket.class) {
            return ((ClientboundSetEquipmentPacket) packet).getEntity();
        }
        if (packet.getClass() == ClientboundTeleportEntityPacket.class) {
            return ((ClientboundTeleportEntityPacket) packet).id();
        }
        return -1;
    }

    /**
     * Whether everybody who listens to this type of packet would do nothing with one about this entity, whoever gets it.
     *
     * @param id      the number in the packet
     * @param entity  the one that it is about, if that is known
     * @param players how many get it
     */
    public boolean nothingToDo(final Object type, final int id, @Nullable final Entity entity, final int players) {
        if (id < 0 || !SWITCH.on()) {
            return false;
        }
        final Slot slot = this.slot(type);
        if (slot == null) {
            return false;
        }
        final Known known = slot.known;
        if (known == null || known.conditions == null || this.timings.get() || this.asynchronous.containsKey(type)) {
            return false;
        }
        for (final ReadListeners.Condition condition : known.conditions) {
            if (!condition.holds(id, entity)) {
                return false;
            }
        }
        slot.left += players;
        return true;
    }

    /** Notes that the listeners of this type are called for so many players. */
    public void called(final Object type, final int players) {
        final Slot slot = this.slot(type);
        if (slot != null) {
            slot.called += players;
        }
    }

    /** Verify mode: who listens to it. */
    public List<String> names(final Object type) {
        final Slot slot = this.slot(type);
        final Known known = slot == null ? null : slot.known;
        return known == null ? List.of() : known.names;
    }

    /** For {@code /weft plugins}: adds one row for each type that was sent since the last time. */
    void report(final List<QuietReport.Row> rows) {
        for (final Map.Entry<Object, Slot> entry : this.slots.entrySet()) {
            final Slot slot = this.slot(entry.getKey());
            final Known known = slot == null ? null : slot.known;
            if (known == null) {
                continue;
            }
            final List<String> why = new ArrayList<>(known.unknown);
            if (why.isEmpty()) {
                if (this.timings.get()) {
                    why.add("the timings of ProtocolLib are on");
                } else if (this.asynchronous.containsKey(entry.getKey())) {
                    why.add("an asynchronous handler");
                } else {
                    why.add("packets that concern " + String.join(", ", known.names));
                }
            }
            rows.add(new QuietReport.Row(entry.getKey().toString().replaceFirst("\\[.*", ""), slot.called, slot.left, why));
            slot.called = 0L;
            slot.left = 0L;
        }
    }
}
