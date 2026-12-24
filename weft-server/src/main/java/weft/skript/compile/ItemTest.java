package weft.skript.compile;

import net.minecraft.server.level.ServerPlayer;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.event.Event;
import org.bukkit.event.player.PlayerBucketEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import weft.Verify;
import weft.Weft;
import weft.skript.SkriptPatches;

/**
 * A condition on what a player wears or holds, like "name of player's boots contains ..." or "player's helmet is a diamond
 * helmet", at one place in a script. Skript copies the item and all that is written on it each time. The player keeps the
 * answer, and it holds until the item is another one.
 */
public final class ItemTest {

    /** Stands for the slot that the player holds. */
    private static final long HELD = 1L << 62;

    private final Object condition;
    private final long slots;
    /** The player, a part that can be asked for as often as one likes. */
    final Object player;
    private final Hands hands;
    private final Seat seat = Seat.take();
    // for the log
    private int asked;
    private int kept;

    private ItemTest(final Object condition, final long slots, final Object player, final Hands hands) {
        this.condition = condition;
        this.slots = slots;
        this.player = player;
        this.hands = hands;
        if (Compiler.TELL) {
            Still.tell(this);
        }
    }

    @Override
    public String toString() {
        return this.condition + ": asked " + this.asked + ", " + this.kept + " times the item was the same";
    }

    /** Null if the condition is about something else as well. */
    static ItemTest of(final Writer writer, final Object condition, final Hands hands) {
        final Object[] player = new Object[1];
        final long slots = switch (type(writer, condition)) {
            case "org.skriptlang.skript.common.properties.conditions.PropCondContains" -> isConstant(writer, Tree.get(condition, "needles")) ? slotsOf(writer, Tree.get(condition, "haystack"), player) : 0L;
            case "ch.njol.skript.conditions.CondIsSet" -> slotsOf(writer, Tree.get(condition, "expr"), player);
            case "ch.njol.skript.conditions.CondCompare" -> Tree.get(condition, "third") == null && isPlainItem(writer, Tree.get(condition, "second")) ? slotsOf(writer, Tree.get(condition, "first"), player) : 0L;
            default -> 0L;
        };
        if (slots == 0L || !writer.isOne(player[0]) || !Pure.is(player[0], writer.skript)) {
            return null;
        }
        final Elements.Uses uses = writer.elements.of(player[0]);
        return uses.all || !uses.names.isEmpty() || !uses.firsts.isEmpty() ? null : new ItemTest(condition, slots, player[0], hands);
    }

    private static String type(final Writer writer, final Object of) {
        return of == null || of.getClass().getClassLoader() != writer.skript ? "" : of.getClass().getName();
    }

    private static long slotsOf(final Writer writer, final Object expression, final Object[] player) {
        switch (type(writer, expression)) {
            case "org.skriptlang.skript.common.properties.expressions.PropExprName" -> {
                return slotsOf(writer, Tree.get(expression, "expr"), player);
            }
            case "ch.njol.skript.expressions.ExprLore" -> {
                final Object line = Tree.get(expression, "lineNumber");
                return line == null || isConstant(writer, line) ? slotsOf(writer, Tree.get(expression, "item"), player) : 0L;
            }
            case "ch.njol.skript.lang.util.ConvertedExpression" -> {
                return slotsOf(writer, Tree.get(expression, "source"), player);
            }
            case "ch.njol.skript.expressions.ExprArmorSlot" -> {
                player[0] = Tree.get(expression, "expr");
                return Tree.get(expression, "slots") == null || !Tree.call(expression, "getTime").equals(0) ? 0L : worn(writer, Tree.get(expression, "slots"));
            }
            case "ch.njol.skript.expressions.ExprTool" -> {
                player[0] = Tree.get(expression, "expr");
                return !Tree.call(expression, "getTime").equals(0) ? 0L : Tree.is(expression, "offHand") ? Carried.OFFHAND : HELD;
            }
            default -> {
                return 0L;
            }
        }
    }

    /** The slots of these pieces, 0 if it is not known which. */
    static long worn(final Writer writer, final Object slots) {
        if (!type(writer, slots).endsWith("Literal")) {
            return 0L;
        }
        long found = 0L;
        for (final Object slot : (Object[]) Tree.call(slots, "getAll")) {
            final long bit = switch (slot.toString()) {
                case "HEAD" -> Carried.HEAD;
                case "CHEST" -> Carried.CHEST;
                case "LEGS" -> Carried.LEGS;
                case "FEET" -> Carried.FEET;
                default -> 0L;
            };
            if (bit == 0L) {
                return 0L;
            }
            found |= bit;
        }
        return found;
    }

    static boolean isConstant(final Writer writer, final Object expression) {
        final String type = type(writer, expression);
        return type.endsWith("Literal") || type.equals("ch.njol.skript.lang.LiteralString") || type.equals("ch.njol.skript.lang.VariableString") && Tree.is(expression, "isSimple");
    }

    /** An item that a script names, without a number that says how worn it is. */
    static boolean isPlainItem(final Writer writer, final Object expression) {
        if (!type(writer, expression).endsWith("Literal")) {
            return false;
        }
        for (final Object item : (Object[]) Tree.call(expression, "getAll")) {
            if (!type(writer, item).equals("ch.njol.skript.aliases.ItemType")) {
                return false;
            }
            for (final Object data : (java.util.List<?>) Tree.call(item, "getTypes")) {
                if (!(Tree.call(data, "getStack") instanceof final org.bukkit.inventory.ItemStack stack) || stack.hasItemMeta() && stack.getItemMeta() instanceof final org.bukkit.inventory.meta.Damageable worn && worn.hasDamage()) {
                    return false;
                }
            }
        }
        return true;
    }

    /** What the condition says. */
    public static boolean holds(final Object value, final ItemTest test, final Event event) {
        if (value == null || value.getClass() != CraftPlayer.class || !SkriptPatches.ITEMS_KEPT.on() || event instanceof PlayerItemHeldEvent || event instanceof PlayerBucketEvent) {
            return test.hands.check(test.condition, event);
        }
        final ServerPlayer player = ((CraftPlayer) value).getHandle();
        final long slots = test.slots == HELD ? 1L << player.getInventory().selected : test.slots;
        final int settings = test.hands.settings();
        ++test.asked;
        Note note = test.seat.note(player.weft$notes);
        if (note != null && note.settings == settings && note.items.slots == slots && note.items.isSame(player)) {
            final boolean kept = note.answer == Note.SOMETHING;
            ++test.kept;
            if (Weft.VERIFY) {
                final boolean now = test.hands.check(test.condition, event);
                Verify.check("skript.itemtests", kept == now, () -> test.condition + " for " + value + ": " + kept);
                return now;
            }
            return kept;
        }
        final boolean now = test.hands.check(test.condition, event);
        if (player.valid) {
            if (note == null) {
                note = new Note(test.seat.serial);
                Note.room(player, test.seat.place)[test.seat.place] = note;
            }
            note.settings = settings;
            note.items = new Carried(player, slots);
            note.answer = now ? Note.SOMETHING : Note.NOTHING;
        }
        return now;
    }
}
