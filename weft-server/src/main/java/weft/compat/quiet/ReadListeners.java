package weft.compat.quiet;

import java.io.InputStream;
import java.lang.invoke.MethodHandles;
import java.lang.ref.WeakReference;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.world.entity.Entity;
import org.bukkit.plugin.RegisteredListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import weft.compat.ClassSum;
import weft.entity.ClassInfo;

/**
 * The listeners of plugins that somebody has read, and when each of them does nothing. Only then may it be left out. A
 * listener counts as read if the sum of its class is the one below, whatever version the plugin says it has.
 *
 * <p>Nothing is guessed: a line is added here after reading the class, together with the condition that it tests first.
 * {@code /weft plugins} shows which listeners would be worth it.</p>
 */
final class ReadListeners {

    /** One listener for packets: whether it does nothing with a packet about this entity. Must not hold on to its plugin. */
    interface Condition {
        /**
         * @param id     the number in the packet
         * @param entity the one that the packet is about, null if the caller does not know it
         */
        boolean holds(int id, @Nullable Entity entity);
    }

    private static final Logger LOGGER = LoggerFactory.getLogger("Weft");

    // Citizens 2.0.37, build 3760, and every other build with the same classes
    private static final String CITIZENS_PACKETS = "net.citizensnpcs.ProtocolLibListener";
    private static final String CITIZENS_EVENTS = "net.citizensnpcs.EventListen";
    private static final Map<String, String> SUMS = Map.of(
        CITIZENS_PACKETS, "1d15a1b7537abfc0",
        CITIZENS_PACKETS + "$1", "e72db2a954df31f3", // equipment
        CITIZENS_PACKETS + "$2", "49e5a7890b822b68", // metadata
        CITIZENS_PACKETS + "$4", "9fc60896d8bf680a", // turns, moves with a turn, teleports
        CITIZENS_EVENTS, "54e792c4acc8e922"
    );

    private static final ClassValue<Boolean> READ = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            final String expected = SUMS.get(type.getName());
            if (expected == null) {
                return false;
            }
            String sum = "missing";
            try (InputStream in = type.getClassLoader().getResourceAsStream(type.getName().replace('.', '/') + ".class")) {
                if (in != null) {
                    sum = ClassSum.of(in.readAllBytes());
                }
            } catch (final Exception e) {
                sum = e.toString();
            }
            if (!sum.equals(expected)) {
                LOGGER.info("{} is not the one that Weft knows ({}): it is called as on Paper", type.getName(), sum);
                return false;
            }
            return true;
        }
    };

    private ReadListeners() {
    }

    static boolean isRead(final Class<?> type) {
        return READ.get(type);
    }

    /** Whether what plugins see of this entity is an object of the server. Then it is nothing that a plugin has made, for example an NPC. */
    static boolean isServersOwn(final Entity entity) {
        return ClassInfo.isVanilla(entity.getBukkitEntity().getClass());
    }

    /**
     * What {@code getNPCFromPacket} asks in {@code ProtocolLibListener}: it takes the entity with this number out of the
     * world and looks whether that is an {@code NPCHolder}.
     */
    private static final Condition NO_NPC = (id, entity) -> entity != null && entity.level().getEntity(id) == entity && isServersOwn(entity);

    /** @return null if nobody has read it */
    @Nullable
    static Condition ofPacketListener(final Object listener, final Class<?> packetAdapter) {
        final Class<?> type = listener.getClass();
        if (type.getSuperclass() != packetAdapter || !isRead(type)) {
            return null;
        }
        final String name = type.getName();
        if (name.equals(CITIZENS_PACKETS + "$1") || name.equals(CITIZENS_PACKETS + "$2")) {
            return isRead(type.getEnclosingClass()) ? NO_NPC : null;
        }
        if (name.equals(CITIZENS_PACKETS + "$4")) {
            final Class<?> outer = type.getEnclosingClass();
            if (!isRead(outer)) {
                return null;
            }
            // The entities that turn to each player in another way, by their number.
            final WeakReference<Map<?, ?>> turning;
            try {
                final MethodHandles.Lookup own = MethodHandles.lookup();
                final Object of = MethodHandles.privateLookupIn(type, own).findVarHandle(type, "this$0", outer).get(listener);
                turning = new WeakReference<>((Map<?, ?>) MethodHandles.privateLookupIn(outer, own).findVarHandle(outer, "rotationTraits", Map.class).get(of));
            } catch (final ReflectiveOperationException e) {
                LOGGER.warn("{} is called as on Paper", name, e);
                return null;
            }
            return (id, entity) -> {
                final Map<?, ?> now = turning.get();
                return now != null && !now.containsKey(id);
            };
        }
        return null;
    }

    /** Whether it does nothing with an {@code EntityMoveEvent} of an entity that is the server's own. */
    static boolean isMoveListener(final RegisteredListener registered) {
        if (registered.getClass() != RegisteredListener.class) {
            return false;
        }
        final Class<?> code = registered.getExecutor().getClass();
        // Citizens registers a lambda, the only one of this class for this event.
        return code.isHidden() && code.getNestHost().getName().equals(CITIZENS_EVENTS) && isRead(code.getNestHost());
    }
}
