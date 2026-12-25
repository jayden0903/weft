package weft.compat.grim;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.List;
import org.jspecify.annotations.Nullable;
import weft.Switch;

/**
 * Packets that say where an entity goes. In a fight they are most of what GrimAC gets: every player sees every other one move in every tick. Only one
 * of its checks wants them, and all it needs are a few numbers. So it is given those from the bytes of the packet: no buffer, no event, no wrapper and no
 * promise, and the packet goes on as in {@link weft.net.Pass}. What it does with the numbers, the transactions it sends and the tasks it keeps are the same.
 *
 * <p>The layout is that of the packets of Minecraft 1.21.2 up to 1.21.11. Only for clients of the server's own version.</p>
 */
public final class Moves {

    public static final Switch SWITCH = Grim.part("moves");

    public static final int STEP = 0;
    public static final int STEP_AND_ROTATION = 1;
    public static final int ROTATION = 2;
    public static final int SYNC = 3;
    /** Their names in GrimAC, by these numbers. */
    static final List<String> TYPES = List.of("ENTITY_RELATIVE_MOVE", "ENTITY_RELATIVE_MOVE_AND_ROTATION", "ENTITY_ROTATION", "ENTITY_POSITION_SYNC");
    /** Bytes behind the number of the entity. */
    private static final int[] LENGTHS = {3 * 2 + 1, 3 * 2 + 2 + 1, 2 + 1, 6 * 8 + 2 * 4 + 1};

    private static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.BIG_ENDIAN);
    private static final VarHandle INT = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN);
    private static final VarHandle SHORT = MethodHandles.byteArrayViewVarHandle(short[].class, ByteOrder.BIG_ENDIAN);
    private static final Float[] ANGLES = new Float[256];

    static {
        final float scale = 0.7111111F;
        for (int i = 0; i < ANGLES.length; ++i) {
            ANGLES[i] = (byte) i / scale * scale; // it divides when it reads and multiplies when it uses it, which is not always the same number again
        }
    }

    private Moves() {
    }

    /** Where the number of the entity starts. */
    private static int start(final byte[] bytes, final int from) {
        return bytes[from] >= 0 ? from + 1 : from + 2;
    }

    /** Where the content behind the number of the entity starts, -1 if the packet is not as long as it has to be. */
    public static int content(final int kind, final byte[] bytes, final int from, final int to) {
        int at = start(bytes, from);
        final int last = Math.min(to, at + 5);
        while (at < last) {
            if (bytes[at++] >= 0) {
                return to - at == LENGTHS[kind] ? at : -1;
            }
        }
        return -1;
    }

    /** Only if {@link #content} has found something. */
    public static int entity(final byte[] bytes, final int from) {
        int entity = 0;
        for (int at = start(bytes, from), shift = 0; ; ++at, shift += 7) {
            entity |= (bytes[at] & 127) << shift;
            if (bytes[at] >= 0) {
                return entity;
            }
        }
    }

    public static double step(final byte[] bytes, final int at) {
        return (short) SHORT.get(bytes, at) / 4096.0;
    }

    public static double place(final byte[] bytes, final int at) {
        return Double.longBitsToDouble((long) LONG.get(bytes, at));
    }

    /** @param at the {@link #content} */
    public static @Nullable Float yaw(final int kind, final byte[] bytes, final int at) {
        return rotation(kind, bytes, at, 0);
    }

    public static @Nullable Float pitch(final int kind, final byte[] bytes, final int at) {
        return rotation(kind, bytes, at, 1);
    }

    private static @Nullable Float rotation(final int kind, final byte[] bytes, final int at, final int which) {
        return switch (kind) {
            case STEP_AND_ROTATION -> ANGLES[bytes[at + 6 + which] & 255];
            case ROTATION -> ANGLES[bytes[at + which] & 255];
            case SYNC -> Float.intBitsToFloat((int) INT.get(bytes, at + 48 + 4 * which));
            default -> null;
        };
    }

    /** Verify mode. */
    public static String state(final double x, final double y, final double z, final float yaw, final float pitch, final int used, final int sent) {
        return x + " " + y + " " + z + " " + yaw + " " + pitch + " " + used + " " + sent;
    }
}
