package weft.lane;

import java.util.List;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.world.phys.Vec3;
import weft.area.Areas;
import weft.area.Here;

/**
 * Turns that are code of a plugin: an entity whose class, goals or controllers come from one, or that carries such an entity. Nobody knows what they do, so the main thread runs the whole turn, as a
 * lane turn with the area at rest. It costs the area one call instead of one for each event.
 */
public final class PluginTurns {

    private static final ClassLoader SERVER = PluginTurns.class.getClassLoader();
    /** Faster than this, in blocks per tick, an entity may leave the land around its area within its turn. */
    private static final double FAST = 48.0;
    /** Every so many ticks all entities are looked at again: a plugin can have put something of its own into one. */
    private static final int AGAIN = 256;

    /** What {@link Entity#weft$plugins} has to be, with 0 or 1 added. Goes up when a plugin adds something to any entity. */
    private static volatile int epoch = 2;

    private PluginTurns() {
    }

    /** Whether this object is code of a plugin. */
    public static boolean isOfPlugin(@javax.annotation.Nullable final Object object) {
        return object != null && isOfPlugin(object.getClass());
    }

    /**
     * Whether a connection, its listener or its player is of a class of a plugin. No area and no team ticks such a player: the main thread does it when the areas are done, in the loop of
     * {@code ServerConnectionListener.tick}, as in Paper.
     */
    public static boolean isOfPlugin(final Connection connection, final ServerGamePacketListenerImpl listener) {
        return isOfPlugin(listener.getClass()) || isOfPlugin(connection.getClass()) || isOfPlugin(listener.player.getClass());
    }

    static boolean isOfPlugin(final Class<?> type) {
        final ClassLoader loader = type.getClassLoader();
        return loader != SERVER && loader != null && loader != ClassLoader.getPlatformClassLoader();
    }

    /** Something was given to an entity that runs in its turn. If it is a plugin's, the entity is looked at again. */
    public static void added(final Object behaviour) {
        if (Areas.ENABLED && (behaviour instanceof com.destroystokyo.paper.entity.ai.PaperCustomGoal<?> || isOfPlugin(behaviour))) {
            lookAgain();
        }
    }

    private static synchronized void lookAgain() {
        epoch += 2;
    }

    /** Main thread, once per tick while areas run on several threads. */
    public static void tick(final int tickCount) {
        if (tickCount % AGAIN == 0) {
            lookAgain();
        }
    }

    /** One turn, by whoever runs the area. */
    public static void run(final Here here, final Entity entity, final Consumer<Entity> turn) {
        if (!here.ofAreaThread) {
            turn.accept(entity);
        } else if (needsMain(entity)) {
            LaneStats.wholeTurn();
            Lane.call(here, () -> turn.accept(entity));
        } else {
            final Vec3 speed = entity.getDeltaMovement();
            if (Math.abs(speed.x) > FAST || Math.abs(speed.z) > FAST) {
                Lane.call(here, () -> {
                    Lane.reach(entity.level(), entity.getBoundingBox().expandTowards(speed).inflate(16.0));
                    turn.accept(entity);
                });
            } else {
                turn.accept(entity);
            }
        }
    }

    public static boolean needsMain(final Entity entity) {
        final int epoch = PluginTurns.epoch;
        int seen = entity.weft$plugins;
        if ((seen & ~1) != epoch) {
            entity.weft$plugins = seen = epoch | (look(entity) ? 1 : 0);
        }
        return (seen & 1) != 0 || entity.isVehicle() && anyNeedsMain(entity.getPassengers());
    }

    /**
     * Whether an area thread is about to do something to an entity whose class is a plugin's: hit it, push it, click it. What the entity does then is code of the plugin, so the turn hands that part to
     * the main thread, before anything of it has happened. Questions that change nothing ({@code isAlive}, {@code isPushable}) are asked on the area thread.
     */
    public static boolean isGuest(@javax.annotation.Nullable final Entity entity) {
        return entity != null && !entity.weft$classInfo.serverClass() && Lane.isCall();
    }

    /** Does something to an entity, on the main thread if {@link #isGuest}. */
    public static void on(final Entity entity, final Runnable task) {
        if (isGuest(entity)) {
            Lane.call(task);
        } else {
            task.run();
        }
    }

    private static boolean anyNeedsMain(final List<Entity> passengers) {
        for (int i = 0; i < passengers.size(); ++i) {
            if (needsMain(passengers.get(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean look(final Entity entity) {
        if (isOfPlugin(entity)) {
            return true;
        }
        if (entity instanceof final net.minecraft.world.entity.LivingEntity living && living.getBrain().weft$ofPlugin) {
            return true;
        }
        return entity instanceof final Mob mob
            && (look(mob.goalSelector) || look(mob.targetSelector) || isOfPlugin(mob.getMoveControl()) || isOfPlugin(mob.getLookControl()) || isOfPlugin(mob.getJumpControl()) || isOfPlugin(mob.getNavigation()));
    }

    private static boolean look(final GoalSelector selector) {
        if (isOfPlugin(selector)) {
            return true;
        }
        for (final WrappedGoal goal : selector.getAvailableGoals()) {
            if (goal.getGoal() instanceof com.destroystokyo.paper.entity.ai.PaperCustomGoal<?> || isOfPlugin(goal.getGoal())) {
                return true;
            }
        }
        return false;
    }

    /** The ticker of a block entity whose class or ticker is a plugin's asks for the main thread each time. All others are given back as they are. */
    public static TickingBlockEntity ticker(final TickingBlockEntity ticking, final BlockEntity blockEntity, final Object ticker) {
        return Areas.ENABLED && (isOfPlugin(blockEntity) || isOfPlugin(ticker)) ? new OnMain(ticking) : ticking;
    }

    private record OnMain(TickingBlockEntity target) implements TickingBlockEntity {

        @Override
        public void tick() {
            Lane.call(this.target::tick);
        }

        @Override
        public boolean isRemoved() {
            return this.target.isRemoved();
        }

        @Override
        public BlockPos getPos() {
            return this.target.getPos();
        }

        @Override
        public String getType() {
            return this.target.getType();
        }

        @Override
        public boolean weft$isIdle(final ServerLevel level) {
            return this.target.weft$isIdle(level);
        }

        @Override
        public TickingBlockEntity weft$target() {
            return this.target.weft$target();
        }

        @Override
        public boolean weft$chunkTicks(final Level level) {
            return this.target.weft$chunkTicks(level);
        }
    }
}
