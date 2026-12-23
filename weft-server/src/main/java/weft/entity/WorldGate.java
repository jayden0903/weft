package weft.entity;

import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.border.BorderStatus;
import net.minecraft.world.level.border.WorldBorder;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.RegisteredListener;
import weft.MainEpoch;
import weft.Verify;
import weft.Weft;
import weft.state.Shared;
import weft.state.TurnState;

/**
 * One number for everything around an entity that hardly ever changes: the world border, the difficulty, the game rules, the Paper
 * and Spigot configuration, the tags and the listeners of the events in {@link #watch}. A record of an entity keeps
 * {@link #of} and holds as long as that returns the same.
 *
 * <p>Changes in one level count for all levels, but the number does not say for which level it was given: a record has to be dropped
 * when its entity changes the level. Teams are not in it, and neither are fields of the configuration that a plugin sets
 * directly. State of the kind "a counter that only grows".</p>
 */
public final class WorldGate {

    private static final List<HandlerList> LISTS = new ArrayList<>();
    private static RegisteredListener[][] listeners = {};

    /** Compare for equality, it may overflow. Never negative as long as it does not. */
    private static int value;
    /** Negative numbers that are given out only once, see {@link #of}. */
    private static int unsteady;
    /** {@link MainEpoch} when the listeners were compared for the last time. */
    private static int epoch;

    /** Only with {@link Weft#VERIFY}: what a level looked like at which number. */
    private static final Map<ServerLevel, Settings> SEEN = new WeakHashMap<>();

    private record Settings(int gate, String values) {
    }

    private WorldGate() {
    }

    /** One of the things has changed. Call it after the change. */
    public static synchronized void changed() {
        VarHandle.releaseFence(); // whoever finds the new number has to find what has changed too
        ++value;
    }

    /**
     * From now on another list of listeners is a change too. The listeners are compared after every event that has any and before
     * every entity loop, because nothing reports them: a plugin registers them from its own code. So one that registers a listener
     * from a method that it overrides is noticed at the next event or tick.
     */
    public static synchronized void watch(final HandlerList list) {
        if (!LISTS.contains(list)) {
            LISTS.add(list);
            listeners = new RegisteredListener[LISTS.size()][];
            compareListeners();
        }
    }

    /** The current number. While the world border moves every call gives another one, so that no record holds. */
    public static int of(final ServerLevel level) {
        if (Shared.isShared()) {
            return ofShared(level);
        }
        if (epoch != MainEpoch.now()) {
            compareListeners();
        }
        return isSteady(level.getWorldBorder()) ? value : nextUnsteady();
    }

    /** Each turn has its own epoch, so each compares for itself. What changes is still only one number. */
    private static int ofShared(final ServerLevel level) {
        final TurnState turn = TurnState.now();
        final int now = turn.epoch();
        if (turn.comparedAt != now) {
            turn.comparedAt = now;
            compareListeners();
        }
        final int gate = value;
        VarHandle.loadLoadFence();
        return isSteady(level.getWorldBorder()) ? gate : nextUnsteady();
    }

    /** The same without the listeners and without the border while it moves, for what does not depend on them. */
    static int settings() {
        return value;
    }

    private static boolean isSteady(final WorldBorder border) {
        return border.getStatus() == BorderStatus.STATIONARY;
    }

    private static synchronized int nextUnsteady() {
        unsteady = unsteady == Integer.MIN_VALUE ? -1 : unsteady - 1;
        return unsteady;
    }

    /** Before the entity loop of a level: scheduler tasks and commands do not change the epoch. */
    public static void startLoop(final ServerLevel level) {
        compareListeners();
        if (Weft.VERIFY) {
            verify(level);
        }
    }

    private static synchronized void compareListeners() {
        if (!Shared.isShared()) {
            epoch = MainEpoch.now();
        }
        for (int i = 0; i < listeners.length; ++i) {
            final RegisteredListener[] current = LISTS.get(i).getRegisteredListeners(); // another array after every change
            if (listeners[i] != current) {
                listeners[i] = current;
                ++value;
            }
        }
    }

    private static synchronized void verify(final ServerLevel level) {
        final WorldBorder border = level.getWorldBorder();
        if (!isSteady(border)) {
            SEEN.remove(level); // it has no number that could hold
            return;
        }
        final Settings now = new Settings(value, level.getDifficulty() + " " + level.getGameRules().createTag() + " " + border.getMinX() + " " + border.getMinZ()
            + " " + border.getMaxX() + " " + border.getMaxZ() + " " + border.getDamagePerBlock() + " " + border.getDamageSafeZone()
            + " " + level.spigotConfig.animalActivationRange + " " + level.spigotConfig.monsterActivationRange
            + " " + level.paperConfig().entities.spawning.despawnRanges + " " + level.paperConfig().entities.behavior.playerInsomniaStartTicks);
        final Settings before = SEEN.put(level, now);
        if (before != null) {
            Verify.check("worldgate", before.gate != now.gate || before.values.equals(now.values), () -> before + " and " + now);
        }
    }
}
