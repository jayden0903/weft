package weft.entity;

import java.util.Arrays;
import net.minecraft.core.NonNullList;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The hands or the armor of a mob. In every tick a mob looks for enchantments in its seven slots and compares them with the
 * seven stacks that it had in the tick before. Most mobs carry nothing, but the 14 references are in four lists that nobody
 * else touches. These lists tell the mob when a slot is written, so that it has to look at them only once.
 */
public final class Equipment extends NonNullList<ItemStack> {

    public static final Switch SWITCH = Switch.of("equipment", true);

    // the values of LivingEntity.weft$equipment
    public static final byte UNKNOWN = 0;
    /** All slots, and all stacks of the tick before, are {@link ItemStack#EMPTY}. That one stays empty. */
    public static final byte NOTHING = 1;
    public static final byte SOMETHING = 2;

    private final LivingEntity owner;

    public Equipment(final int size, final LivingEntity owner) {
        super(Arrays.asList(filled(size)), ItemStack.EMPTY);
        this.owner = owner;
    }

    private static ItemStack[] filled(final int size) {
        final ItemStack[] stacks = new ItemStack[size];
        Arrays.fill(stacks, ItemStack.EMPTY);
        return stacks;
    }

    @Override
    public ItemStack set(final int index, final ItemStack stack) {
        final ItemStack previous = super.set(index, stack);
        this.owner.weft$equipment = UNKNOWN;
        return previous;
    }

    /** Whether the entity certainly carries nothing, now and in the tick before. */
    public static boolean isNothing(final LivingEntity entity) {
        if (entity.weft$equipment != NOTHING || !SWITCH.on()) {
            return false;
        }
        if (Weft.VERIFY) {
            Verify.check("equipment", EquipmentSlot.VALUES.stream().allMatch(slot -> entity.getItemBySlot(slot).isEmpty()), entity::toString);
        }
        return true;
    }

    /** Whether all slots hold the empty stack itself, not one that became empty. */
    public static boolean isNothing(final Iterable<ItemStack> stacks) {
        for (final ItemStack stack : stacks) {
            if (stack != ItemStack.EMPTY) {
                return false;
            }
        }
        return true;
    }
}
