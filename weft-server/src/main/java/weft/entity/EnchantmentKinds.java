package weft.entity;

import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentEffectComponents;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * Which kinds of effects the enchantments of an item have at all. For each block that somebody walks, each hit and each use of an item the game goes through every enchantment of
 * every worn item and asks it for the effects of one kind. Armour with protection, unbreaking and thorns has nothing to say when its owner walks, and the answer
 * belongs to the {@link ItemEnchantments}, which never change: so it is noted there, two bits for each kind, once somebody has asked for it.
 *
 * <p>For visitors only that do nothing with an enchantment without effects of that kind.</p>
 */
public final class EnchantmentKinds {

    public static final Switch SWITCH = Switch.of("enchantkinds", true);

    public static final int DAMAGE_PROTECTION = 0;
    public static final int DAMAGE_IMMUNITY = 1;
    public static final int DAMAGE = 2;
    public static final int SMASH_DAMAGE_PER_FALLEN_BLOCK = 3;
    public static final int KNOCKBACK = 4;
    public static final int ARMOR_EFFECTIVENESS = 5;
    public static final int POST_ATTACK = 6;
    public static final int HIT_BLOCK = 7;
    public static final int ITEM_DAMAGE = 8;
    public static final int ATTRIBUTES = 9;
    public static final int EQUIPMENT_DROPS = 10;
    public static final int LOCATION_CHANGED = 11;
    public static final int TICK = 12;
    public static final int AMMO_USE = 13;
    public static final int PROJECTILE_PIERCING = 14;
    public static final int PROJECTILE_SPAWNED = 15;
    public static final int PROJECTILE_SPREAD = 16;
    public static final int PROJECTILE_COUNT = 17;

    /** In the order of the numbers. */
    private static final DataComponentType<?>[] TYPES = {
        EnchantmentEffectComponents.DAMAGE_PROTECTION, EnchantmentEffectComponents.DAMAGE_IMMUNITY, EnchantmentEffectComponents.DAMAGE,
        EnchantmentEffectComponents.SMASH_DAMAGE_PER_FALLEN_BLOCK, EnchantmentEffectComponents.KNOCKBACK, EnchantmentEffectComponents.ARMOR_EFFECTIVENESS,
        EnchantmentEffectComponents.POST_ATTACK, EnchantmentEffectComponents.HIT_BLOCK, EnchantmentEffectComponents.ITEM_DAMAGE, EnchantmentEffectComponents.ATTRIBUTES,
        EnchantmentEffectComponents.EQUIPMENT_DROPS, EnchantmentEffectComponents.LOCATION_CHANGED, EnchantmentEffectComponents.TICK, EnchantmentEffectComponents.AMMO_USE,
        EnchantmentEffectComponents.PROJECTILE_PIERCING, EnchantmentEffectComponents.PROJECTILE_SPAWNED, EnchantmentEffectComponents.PROJECTILE_SPREAD,
        EnchantmentEffectComponents.PROJECTILE_COUNT
    };

    private EnchantmentKinds() {
    }

    /** Whether no enchantment of the item has effects of this kind. */
    public static boolean none(final ItemEnchantments enchantments, final int kind) {
        if (!SWITCH.on()) {
            return enchantments.isEmpty();
        }
        // The lower half of the bits says what is known, the upper half what there is. A write that another thread overwrites is only done again.
        long kinds = enchantments.weft$kinds;
        if ((kinds >>> kind & 1L) == 0L) {
            kinds |= 1L << kind | (has(enchantments, kind) ? 1L << kind + Integer.SIZE : 0L);
            enchantments.weft$kinds = kinds;
        }
        final boolean none = (kinds >>> kind + Integer.SIZE & 1L) == 0L;
        if (Weft.VERIFY) {
            Verify.check("enchantkinds", none != has(enchantments, kind), () -> enchantments + " and " + TYPES[kind]);
        }
        return none;
    }

    private static boolean has(final ItemEnchantments enchantments, final int kind) {
        for (final Holder<Enchantment> enchantment : enchantments.keySet()) {
            if (enchantment.value().effects().has(TYPES[kind])) {
                return true;
            }
        }
        return false;
    }
}
