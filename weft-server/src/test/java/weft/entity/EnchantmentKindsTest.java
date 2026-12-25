package weft.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentEffectComponents;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class EnchantmentKindsTest {

    private static List<Holder.Reference<Enchantment>> enchantments;

    @BeforeAll
    static void start() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        enchantments = VanillaRegistries.createLookup().lookupOrThrow(Registries.ENCHANTMENT).listElements().toList();
    }

    private static boolean none(final ItemEnchantments item, final DataComponentType<?> type) {
        return item.keySet().stream().noneMatch(enchantment -> enchantment.value().effects().has(type));
    }

    @Test
    void whatIsNotedIsWhatTheEnchantmentsHave() {
        final Random random = new Random(3);
        boolean some = false;
        for (int round = 0; round < 3000; ++round) {
            final ItemEnchantments.Mutable mutable = new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
            for (int i = random.nextInt(5); i > 0; --i) {
                mutable.set(enchantments.get(random.nextInt(enchantments.size())), 1 + random.nextInt(3));
            }
            final ItemEnchantments item = mutable.toImmutable();
            for (int i = 0; i < 12; ++i) { // in any order, some twice
                switch (random.nextInt(5)) {
                    case 0 -> assertEquals(none(item, EnchantmentEffectComponents.LOCATION_CHANGED), EnchantmentKinds.none(item, EnchantmentKinds.LOCATION_CHANGED));
                    case 1 -> assertEquals(none(item, EnchantmentEffectComponents.DAMAGE_PROTECTION), EnchantmentKinds.none(item, EnchantmentKinds.DAMAGE_PROTECTION));
                    case 2 -> assertEquals(none(item, EnchantmentEffectComponents.POST_ATTACK), EnchantmentKinds.none(item, EnchantmentKinds.POST_ATTACK));
                    case 3 -> assertEquals(none(item, EnchantmentEffectComponents.PROJECTILE_COUNT), EnchantmentKinds.none(item, EnchantmentKinds.PROJECTILE_COUNT));
                    default -> assertEquals(none(item, EnchantmentEffectComponents.ITEM_DAMAGE), EnchantmentKinds.none(item, EnchantmentKinds.ITEM_DAMAGE));
                }
            }
            some |= !EnchantmentKinds.none(item, EnchantmentKinds.LOCATION_CHANGED);
        }
        assertTrue(some);
        assertTrue(EnchantmentKinds.none(ItemEnchantments.EMPTY, EnchantmentKinds.DAMAGE));
    }

    @Test
    void theSlotsAreTheOnesOfTheGroups() {
        int matching = 0;
        for (final Holder<Enchantment> enchantment : enchantments) {
            for (final EquipmentSlot slot : EquipmentSlot.VALUES) {
                final boolean matches = enchantment.value().definition().slots().stream().anyMatch(group -> group.test(slot));
                assertEquals(matches, enchantment.value().matchingSlot(slot));
                matching += matches ? 1 : 0;
            }
        }
        assertFalse(matching == 0);
    }
}
