package weft.skript.compile;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import weft.Verify;
import weft.Weft;
import weft.skript.SkriptPatches;

/**
 * A line of a script that gives a line of a player's scoreboard a text: "set line 3 of player's fastboard to ...". SkBee makes
 * a component of the text and compares both components as texts to find out that nothing has changed. The player keeps the last
 * text and what the board got for it. As long as the board still has exactly this, the same text changes nothing.
 *
 * <p>The handles are parts of a record so that they are constants for the JVM.</p>
 */
public record Sidebar(Object player, int line, Seat seat, Class<?> board, MethodHandle boardOf, MethodHandle lines, MethodHandle formats, MethodHandle reverse,
    MethodHandle component, MethodHandle fromText) {

    private static final String API = "com.shanebeestudios.skbee.api.";

    /** The last text, what the board has for it, and what this has in it, because scripts can change that. */
    private record Shown(String text, Object wrapper, Object component) {
    }

    /** Null if this is something else, or an unknown release of SkBee. */
    static Sidebar of(final Writer writer, final Object changed) {
        final Class<?> type = changed.getClass();
        if (!SkriptPatches.SIDEBAR.enabled() || !type.getName().equals("com.shanebeestudios.skbee.elements.fastboard.expressions.ExprFastBoardLine") || !Addons.asksOnlyItsParts(type)) {
            return null;
        }
        final Object player = Tree.get(changed, "player");
        if (!ItemTest.isConstant(writer, Tree.get(changed, "line")) || !(Writer.literal(Tree.get(changed, "line")) instanceof final Number number) || number.intValue() < 1 || number.intValue() > 15
            || !writer.isOne(player) || !Pure.is(player, writer.skript)) {
            return null;
        }
        try {
            final ClassLoader from = type.getClassLoader();
            final Class<?> manager = from.loadClass(API + "fastboard.FastBoardManager");
            final Class<?> base = from.loadClass(API + "fastboard.FastBoardBase");
            final Class<?> board = from.loadClass(API + "fastboard.FastBoardAdventure");
            final Class<?> wrapper = from.loadClass(API + "wrapper.ComponentWrapper");
            if (!Addons.isRead(manager) || !Addons.isRead(base) || !Addons.isRead(board) || !Addons.isRead(wrapper)) {
                return null;
            }
            final MethodHandles.Lookup look = MethodHandles.publicLookup();
            return new Sidebar(player, number.intValue(), Seat.take(), board,
                look.unreflect(manager.getMethod("getBoard", Player.class)).asType(MethodType.methodType(Object.class, Player.class)),
                getter(base, "lines").asType(MethodType.methodType(Object[].class, Object.class)),
                getter(base, "formats").asType(MethodType.methodType(Object[].class, Object.class)),
                getter(base, "REVERSE"),
                look.unreflect(wrapper.getMethod("getComponent")).asType(MethodType.methodType(Object.class, Object.class)),
                look.unreflect(wrapper.getMethod("fromText", String.class)).asType(MethodType.methodType(Object.class, String.class)));
        } catch (final ReflectiveOperationException e) {
            return null;
        }
    }

    private static MethodHandle getter(final Class<?> of, final String name) throws ReflectiveOperationException {
        final Field field = of.getDeclaredField(name);
        field.setAccessible(true);
        return MethodHandles.lookup().unreflectGetter(field);
    }

    /** Whether the player's board has this text there already. */
    public static boolean has(final Object text, final Object value, final Sidebar sidebar) {
        if (value == null || value.getClass() != CraftPlayer.class || !SkriptPatches.SIDEBAR.on()) {
            return false;
        }
        final CraftPlayer player = (CraftPlayer) value;
        final Note note = sidebar.seat.note(player.getHandle().weft$notes);
        if (note == null || !(note.shown instanceof final Shown shown) || !shown.text.equals(text)) {
            return false;
        }
        try {
            final Object board = (Object) sidebar.boardOf.invokeExact((Player) player);
            if (board == null || board.getClass() != sidebar.board) {
                return false;
            }
            final int at = sidebar.place();
            final Object wrapper = ((Object[]) sidebar.lines.invokeExact(board))[at];
            if (wrapper != shown.wrapper || (Object) sidebar.component.invokeExact(wrapper) != shown.component || ((Object[]) sidebar.formats.invokeExact(board))[at] != null) {
                return false;
            }
            if (Weft.VERIFY) {
                final Object now = (Object) sidebar.fromText.invokeExact((String) text);
                Verify.check("skript.sidebar", wrapper.equals(now), () -> "line " + sidebar.line + ": " + wrapper + ", now " + now);
            }
            return true;
        } catch (final Throwable e) {
            throw sneaky(e);
        }
    }

    /** After the change. */
    public static void got(final Object text, final Object value, final Sidebar sidebar) {
        if (value == null || value.getClass() != CraftPlayer.class || !SkriptPatches.SIDEBAR.on()) {
            return;
        }
        final CraftPlayer player = (CraftPlayer) value;
        final ServerPlayer handle = player.getHandle();
        if (!handle.valid) {
            return;
        }
        try {
            final Object board = (Object) sidebar.boardOf.invokeExact((Player) player);
            if (board == null || board.getClass() != sidebar.board) {
                return;
            }
            final int at = sidebar.place();
            final Object wrapper = ((Object[]) sidebar.lines.invokeExact(board))[at];
            Note note = sidebar.seat.note(handle.weft$notes);
            if (note == null) {
                note = new Note(sidebar.seat.serial);
                Note.room(handle, sidebar.seat.place)[sidebar.seat.place] = note;
            }
            note.shown = wrapper == null ? null : new Shown((String) text, wrapper, (Object) sidebar.component.invokeExact(wrapper));
        } catch (final Throwable e) {
            throw sneaky(e);
        }
    }

    private int place() throws Throwable {
        return (boolean) this.reverse.invokeExact() ? 15 - this.line : this.line - 1;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneaky(final Throwable e) throws T {
        throw (T) e;
    }
}
