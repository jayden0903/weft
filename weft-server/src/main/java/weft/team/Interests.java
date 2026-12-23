package weft.team;

import java.util.Arrays;
import javax.annotation.Nullable;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import weft.area.Gate;

/** What turns search for beyond their reach: classes, entity types and obstacles, each with a number that fits into a bit mask. Changed by the main thread between two passes. */
final class Interests {

    static final int MOST = 64;

    private static Object[] types = {};

    private Interests() {
    }

    static int count() {
        return types.length;
    }

    static Object type(final int index) {
        return types[index];
    }

    /** -1 if no turn has searched for it so far. */
    static int indexOf(final Object type) {
        final Object[] types = Interests.types;
        for (int i = 0; i < types.length; ++i) {
            if (types[i] == type) {
                return i;
            }
        }
        return -1;
    }

    /** -1 if there is no room any more. */
    static int add(final Object type) {
        final int known = indexOf(type);
        if (known >= 0 || types.length == MOST) {
            return known;
        }
        final Object[] more = Arrays.copyOf(types, types.length + 1);
        more[types.length] = type;
        types = more;
        Kind.newInterest();
        return more.length - 1;
    }

    /** Players are read by everybody all the time. In this pass only those write them that are next to them, and whoever carries them. */
    static boolean isForPlayers(final Object type) {
        return type instanceof final Class<?> clazz && Player.class.isAssignableFrom(clazz) || type == EntityType.PLAYER;
    }

    static boolean covers(final Object type, final Entity entity) {
        return type instanceof final Class<?> clazz ? clazz.isInstance(entity) : type == Gate.OBSTACLES ? entity.moonrise$isHardColliding() : entity.getType() == type;
    }

    static long maskOf(final Entity entity) {
        final Object[] types = Interests.types;
        long mask = 0L;
        for (int i = 0; i < types.length; ++i) {
            if (covers(types[i], entity)) {
                mask |= 1L << i;
            }
        }
        return mask;
    }

    static String key(final Object type) {
        return type instanceof final Class<?> clazz ? clazz.getName() : type == Gate.OBSTACLES ? "obstacles" : EntityType.getKey((EntityType<?>)type).toString();
    }

    static int indexOfKey(final String key) {
        for (int i = 0; i < types.length; ++i) {
            if (key(types[i]).equals(key)) {
                return i;
            }
        }
        return -1;
    }

    /** An interest that another run has written down. */
    static void addKey(final String key) {
        if (indexOfKey(key) >= 0) {
            return;
        }
        try {
            add(key.equals("obstacles") ? Gate.OBSTACLES : key.contains(":") ? EntityType.byString(key).orElseThrow() : Class.forName(key));
        } catch (final ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    static String name(@Nullable final Object type) {
        return type instanceof final Class<?> clazz ? clazz.getSimpleName() : type == Gate.OBSTACLES ? "obstacles" : String.valueOf(type);
    }
}
