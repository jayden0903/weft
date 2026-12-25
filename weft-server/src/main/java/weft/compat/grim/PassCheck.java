package weft.compat.grim;

import io.netty.buffer.ByteBuf;
import org.jspecify.annotations.Nullable;
import weft.Verify;

/** Verify mode: whether somebody whom {@link PassPart} would leave out does something with a packet. */
public final class PassCheck {

    private PassCheck() {
    }

    /** What a listener can do to a packet, null if nothing. */
    public static @Nullable String did(final boolean cancelled, final boolean writesAgain, final @Nullable Object wrapper, final boolean tasks, final boolean tasksAfterwards) {
        return cancelled ? "cancelled" : writesAgain ? "written again" : wrapper != null ? "a wrapper is left" : tasks ? "a task is left" : tasksAfterwards ? "a task for later is left" : null;
    }

    /** The same as one number, with the place in the packet. */
    public static long state(final Object buffer, final boolean cancelled, final boolean writesAgain, final @Nullable Object wrapper, final boolean tasks, final boolean tasksAfterwards) {
        final ByteBuf bytes = (ByteBuf) buffer;
        return ((((long) System.identityHashCode(wrapper) << 24) + bytes.readerIndex()) * 31 + bytes.readableBytes()) << 4
            | (cancelled ? 1 : 0) | (writesAgain ? 2 : 0) | (tasks ? 4 : 0) | (tasksAfterwards ? 8 : 0);
    }

    /** Whether the packet is to be handed on as it was. */
    public static boolean leaves(final boolean cancelled, final @Nullable Object wrapper) {
        return !cancelled && wrapper == null;
    }

    public static void same(final String what, final Object listener, final Object packet, final long before, final long after) {
        Verify.check(what, before == after, () -> listener.getClass().getName() + " does something with " + packet);
    }
}
