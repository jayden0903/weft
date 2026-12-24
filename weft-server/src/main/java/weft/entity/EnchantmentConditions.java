package weft.entity;

import java.util.List;
import java.util.Optional;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.enchantment.ConditionalEffect;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.storage.loot.predicates.AllOfCondition;
import net.minecraft.world.level.storage.loot.predicates.DamageSourceCondition;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * Whether an enchantment does something against some damage. The game makes a loot context for each enchantment of each worn item to
 * find out, also for those that have no such effect at all. A damage event asks for the protection twice each time a
 * plugin sets the damage. What the usual enchantments look at is only the kind of damage, which needs no context.
 */
public final class EnchantmentConditions {

    public static final Switch SWITCH = Switch.of("enchantcontext", true);

    private static final int NO = 0;
    private static final int YES = 1;
    private static final int NEEDS_CONTEXT = 2;

    private EnchantmentConditions() {
    }

    /** Whether there is nothing to do for such a list of effects. */
    public static boolean none(final List<?> effects) {
        return effects.isEmpty() && SWITCH.on();
    }

    /** What {@code matches} of the effect says about the context of this damage. */
    public static boolean matches(final Optional<LootItemCondition> condition, final ServerLevel level, final int enchantmentLevel, final Entity entity, final DamageSource source) {
        final int answer = SWITCH.on() ? condition.isEmpty() ? YES : test(condition.get(), level, entity, source) : NEEDS_CONTEXT;
        if (answer != NEEDS_CONTEXT && !Weft.VERIFY) {
            return answer == YES;
        }
        final boolean matches = condition.isEmpty() || condition.get().test(Enchantment.damageContext(level, enchantmentLevel, entity, source));
        if (answer != NEEDS_CONTEXT) {
            Verify.check("enchantcontext", matches == (answer == YES), () -> condition + " with " + source + " is " + matches);
        }
        return matches;
    }

    public static boolean matches(final ConditionalEffect<?> effect, final ServerLevel level, final int enchantmentLevel, final Entity entity, final DamageSource source) {
        return matches(effect.requirements(), level, enchantmentLevel, entity, source);
    }

    private static int test(final LootItemCondition condition, final ServerLevel level, final Entity entity, final DamageSource source) {
        if (condition instanceof DamageSourceCondition(final var predicate)) {
            return predicate.isEmpty() || predicate.get().matches(level, entity.position(), source) ? YES : NO;
        }
        if (condition instanceof InvertedLootItemCondition(final LootItemCondition term)) {
            final int answer = test(term, level, entity, source);
            return answer == NEEDS_CONTEXT ? NEEDS_CONTEXT : YES - answer;
        }
        if (condition instanceof final AllOfCondition all) {
            for (final LootItemCondition term : all.terms) { // up to the first that says no, as the game does; asking twice changes nothing
                final int answer = test(term, level, entity, source);
                if (answer != YES) {
                    return answer;
                }
            }
            return YES;
        }
        return NEEDS_CONTEXT;
    }
}
