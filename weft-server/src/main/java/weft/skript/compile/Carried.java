package weft.skript.compile;

import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMaps;
import java.util.Optional;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import weft.player.Baggage;

/**
 * What a script saw of the items of a player: their kinds, numbers, names, lore and so on, everything but how worn they are.
 * Of that only whether they are at all. In a fight that number changes with every hit.
 */
final class Carried {

    static final int SLOTS = 41;
    static final long ALL = (1L << SLOTS) - 1L;
    static final long FEET = 1L << 36;
    static final long LEGS = 1L << 37;
    static final long CHEST = 1L << 38;
    static final long HEAD = 1L << 39;
    static final long OFFHAND = 1L << 40;

    /** The slots that matter, by their number in the inventory of a player. */
    final long slots;
    /** {@link Baggage#stamp} then: nothing at all has changed since. */
    private int stamp;
    /** For each of them null if it is empty, else the item, its components and their values. */
    private final Object[][] items;
    private final int[] counts;

    Carried(final ServerPlayer player, final long slots) {
        final Inventory inventory = player.getInventory();
        this.slots = slots;
        this.stamp = Baggage.stamp(inventory);
        this.items = new Object[Long.bitCount(slots)][];
        this.counts = new int[this.items.length];
        int at = 0;
        for (long left = slots; left != 0L; left &= left - 1L, ++at) {
            final ItemStack stack = stack(inventory, Long.numberOfTrailingZeros(left));
            if (stack.isEmpty()) {
                continue;
            }
            final Reference2ObjectMap<DataComponentType<?>, Optional<?>> patch = stack.weft$patch();
            final Object[] of = new Object[1 + 2 * patch.size()];
            of[0] = stack.getItem();
            int i = 1;
            for (final Reference2ObjectMap.Entry<DataComponentType<?>, Optional<?>> entry : Reference2ObjectMaps.fastIterable(patch)) {
                of[i++] = entry.getKey();
                of[i++] = entry.getKey() == DataComponents.DAMAGE ? isWorn(entry.getValue()) : entry.getValue();
            }
            this.items[at] = of;
            this.counts[at] = stack.getCount();
        }
    }

    private static Boolean isWorn(final Optional<?> damage) {
        return damage.isPresent() && !damage.get().equals(0);
    }

    private static ItemStack stack(final Inventory inventory, final int slot) {
        return slot < 36 ? inventory.items.get(slot) : slot < 40 ? inventory.armor.get(slot - 36) : inventory.offhand.get(0);
    }

    boolean isSame(final ServerPlayer player) {
        final Inventory inventory = player.getInventory();
        final int now = Baggage.stamp(inventory);
        if (now != 0 && now == this.stamp) {
            return true;
        }
        int at = 0;
        for (long left = this.slots; left != 0L; left &= left - 1L, ++at) {
            final ItemStack stack = stack(inventory, Long.numberOfTrailingZeros(left));
            final Object[] of = this.items[at];
            if (stack.isEmpty()) {
                if (of != null) {
                    return false;
                }
                continue;
            }
            if (of == null || of[0] != stack.getItem() || this.counts[at] != stack.getCount()) {
                return false;
            }
            final Reference2ObjectMap<DataComponentType<?>, Optional<?>> patch = stack.weft$patch();
            if (of.length != 1 + 2 * patch.size()) {
                return false;
            }
            if (of.length == 1) {
                continue;
            }
            int i = 1;
            for (final Reference2ObjectMap.Entry<DataComponentType<?>, Optional<?>> entry : Reference2ObjectMaps.fastIterable(patch)) {
                if (of[i++] != entry.getKey() || of[i++] != (entry.getKey() == DataComponents.DAMAGE ? isWorn(entry.getValue()) : entry.getValue())) {
                    return false;
                }
            }
        }
        this.stamp = now;
        return true;
    }
}
