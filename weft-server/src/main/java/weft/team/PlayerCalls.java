package weft.team;

import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import weft.Switch;

/**
 * Whose second half will call a plugin in this tick, as far as that can be read off before: hunger, healing, the end of an effect, the last bite. At each call the whole team has to stand still, which costs
 * more than the turn. So the server thread runs these players while the others go on with the rest ({@link LoudTurns}), or without that when the team is done, in the order of the list.
 *
 * <p>Players who can touch something of another one keep their order, see {@link PlayerPlan}: whoever comes after such a player and is near him waits with him. Who is missed here calls from the team, as
 * before.</p>
 */
final class PlayerCalls {

    private static final Switch SWITCH = Switch.of("team.callsLater", true);

    // server thread, for the log
    static long passes;
    static long calling;
    static long behind;

    private PlayerCalls() {
    }

    private static boolean has(final HandlerList handlers) {
        return handlers.getRegisteredListeners().length != 0;
    }

    /** @return those for the team, in the same order. Server thread, before the pass */
    static ServerPlayer[] without(final List<ServerPlayer> players) {
        final boolean[] later = calling(players);
        if (later == null) {
            return players.toArray(ServerPlayer[]::new);
        }
        final int size = players.size();
        final int[] queue = new int[size];
        int count = 0;
        for (int i = 0; i < size; ++i) {
            if (later[i]) {
                queue[count++] = i;
            }
        }
        final double[] boxes = new double[size * PlayerPlan.BOX];
        for (int i = 0; i < size; ++i) {
            PlayerPlan.box(boxes, i, players.get(i));
        }
        final int before = count;
        count = addBehind(boxes, later, queue, count);
        behind += count - before;
        final ServerPlayer[] team = new ServerPlayer[size - count];
        for (int i = 0, to = 0; i < size; ++i) {
            if (!later[i]) {
                team[to++] = players.get(i);
            }
        }
        return team;
    }

    /** @return by place whether he will call a plugin, or null if nobody will. Server thread, before the pass */
    @Nullable
    static boolean[] calling(final List<ServerPlayer> players) {
        final int size = players.size();
        final boolean heals = has(EntityRegainHealthEvent.getHandlerList());
        final boolean eats = has(FoodLevelChangeEvent.getHandlerList());
        final boolean hurts = has(EntityDamageEvent.getHandlerList());
        final boolean effects = has(EntityPotionEffectEvent.getHandlerList());
        final boolean consumes = has(PlayerItemConsumeEvent.getHandlerList());
        if (!SWITCH.on() || !heals && !eats && !hurts && !effects && !consumes) {
            return null;
        }
        ++passes;
        boolean[] later = null;
        for (int i = 0; i < size; ++i) {
            final ServerPlayer player = players.get(i);
            if (consumes && player.isUsingItem() && player.getUseItemRemainingTicks() <= 1 || player.getFoodData().weft$calls(player, heals, eats, hurts)
                || !player.activeEffects.isEmpty() && calls(player, heals, hurts, effects)) {
                if (later == null) {
                    later = new boolean[size];
                }
                later[i] = true;
                ++calling;
            }
        }
        return later;
    }

    /**
     * Adds everybody who has to wait for one of those that are in the queue already: who comes after him in the list and is near him.
     *
     * @return how many are in the queue now
     */
    static int addBehind(final double[] boxes, final boolean[] later, final int[] queue, int count) {
        for (int next = 0; next < count; ++next) {
            final int one = queue[next];
            for (int other = one + 1; other < later.length; ++other) {
                if (!later[other] && PlayerPlan.meet(boxes, one, other)) {
                    later[other] = true;
                    queue[count++] = other;
                }
            }
        }
        return count;
    }

    /** Whether an effect ends in this tick, heals or hurts. */
    private static boolean calls(final ServerPlayer player, final boolean heals, final boolean hurts, final boolean effects) {
        for (final MobEffectInstance effect : player.activeEffects.values()) {
            if (effects && !effect.isInfiniteDuration() && effect.getDuration() <= 1) {
                return true;
            }
            final Holder<MobEffect> type = effect.getEffect();
            if ((heals && type == MobEffects.REGENERATION || hurts && (type == MobEffects.POISON || type == MobEffects.WITHER))
                && type.value().shouldApplyEffectTickThisTick(effect.isInfiniteDuration() ? player.tickCount : effect.getDuration(), effect.getAmplifier())) {
                return true;
            }
        }
        return false;
    }

    /** For the log, or null. */
    @Nullable
    static String report() {
        return passes == 0L ? null : String.format(java.util.Locale.ROOT, "players who call plugins: %.1f of a pass, and %.1f behind them", (double)calling / passes, (double)behind / passes);
    }
}
