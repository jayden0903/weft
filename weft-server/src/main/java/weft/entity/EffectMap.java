package weft.entity;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;
import net.minecraft.core.Holder;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.LivingEntity;

/**
 * {@code LivingEntity.activeEffects}, which tells the entity when something may have been added. Every turn asks half a dozen
 * times for an effect and nearly every mob has none, so the entity remembers that itself. A plugin can write to the map directly.
 */
public final class EffectMap extends HashMap<Holder<MobEffect>, MobEffectInstance> {

    private final transient LivingEntity owner;

    public EffectMap(final LivingEntity owner) {
        this.owner = owner;
    }

    @Override
    public MobEffectInstance put(final Holder<MobEffect> key, final MobEffectInstance value) {
        this.owner.weft$mayHaveEffects = true;
        return super.put(key, value);
    }

    @Override
    public void putAll(final Map<? extends Holder<MobEffect>, ? extends MobEffectInstance> map) {
        this.owner.weft$mayHaveEffects = true;
        super.putAll(map);
    }

    @Override
    public MobEffectInstance putIfAbsent(final Holder<MobEffect> key, final MobEffectInstance value) {
        this.owner.weft$mayHaveEffects = true;
        return super.putIfAbsent(key, value);
    }

    @Override
    public MobEffectInstance computeIfAbsent(final Holder<MobEffect> key, final Function<? super Holder<MobEffect>, ? extends MobEffectInstance> function) {
        this.owner.weft$mayHaveEffects = true;
        return super.computeIfAbsent(key, function);
    }

    @Override
    public MobEffectInstance compute(final Holder<MobEffect> key, final BiFunction<? super Holder<MobEffect>, ? super MobEffectInstance, ? extends MobEffectInstance> function) {
        this.owner.weft$mayHaveEffects = true;
        return super.compute(key, function);
    }

    @Override
    public MobEffectInstance merge(final Holder<MobEffect> key, final MobEffectInstance value, final BiFunction<? super MobEffectInstance, ? super MobEffectInstance, ? extends MobEffectInstance> function) {
        this.owner.weft$mayHaveEffects = true;
        return super.merge(key, value, function);
    }
}
