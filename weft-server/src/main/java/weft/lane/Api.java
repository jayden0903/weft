package weft.lane;

import io.papermc.paper.inventory.PaperInventoryCustomHolderContainer;
import io.papermc.paper.math.Position;
import java.lang.reflect.Member;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.MerchantContainer;
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import org.bukkit.Location;
import org.bukkit.block.BlockState;
import org.bukkit.craftbukkit.block.CraftBlockEntityState;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.util.BoundingBox;
import weft.area.Areas;
import weft.area.Here;

/**
 * The gates of the objects that plugins hold: the first line of every method in CraftBukkit that touches something of the server. A listener may reach everything anywhere, so whatever it
 * looks at has to be at rest until its lane turn is over, see {@link Lane#reach}.
 *
 * <p>One read of a static while no areas run, which is where tasks, commands and packets are handled. An area thread is let through: it may only come here with its own things, and
 * listeners never run on it. So are threads of plugins, which get what they get in Paper.</p>
 *
 * <p>What does not know to whom it belongs, like the mirror of an item, is <b>stamped</b> with the lane turn in which it was made. It is safe as long as that lasts, because it was found through
 * something that rests until then. If a plugin keeps it and uses it in a later one, everything rests.</p>
 */
public final class Api {

    /** The lane turn that runs. Between ticks and at the front it is that of the tick. Main thread only, others read something and do no harm. */
    private static long turn = 1L;
    private static long last = 1L;
    /** The turn of an area thread for which it runs, see {@link Here#stamp}. */
    private static long caller;

    private Api() {
    }

    // ---- lane turns, for Lane

    /** @return the one around it, for {@link #endTurn} */
    static long beginTurn() {
        final long outer = turn;
        nextTurn();
        return outer;
    }

    static void endTurn(final long outer) {
        turn = outer;
    }

    /** For {@link #back}, after something that has failed in the middle. */
    static void back(final long turnBefore, final long callerBefore) {
        turn = turnBefore;
        caller = callerBefore;
    }

    static long turn() {
        return turn;
    }

    static long caller() {
        return caller;
    }

    static void nextTurn() {
        turn = ++last; // never 0, which is for what belongs to nobody else
    }

    /** @return that of the lane turn around it */
    static long caller(final long stamp) {
        final long outer = caller;
        caller = stamp;
        return outer;
    }

    // ---- gates

    public static void entity(final Entity entity) {
        if (Areas.isAsking() && isLane()) {
            Lane.reach(entity);
        }
    }

    public static void at(@Nullable final LevelAccessor level, final BlockPos pos) {
        if (Areas.isAsking() && isLane() && !Lane.looks(level, pos.getX() >> 4, pos.getZ() >> 4)) {
            chunkNow(level, pos.getX() >> 4, pos.getZ() >> 4);
        }
    }

    public static void at(@Nullable final LevelAccessor level, final double x, final double z) {
        if (Areas.isAsking() && isLane() && !Lane.makes(level, Mth.floor(x) >> 4, Mth.floor(z) >> 4)) {
            chunkNow(level, Mth.floor(x) >> 4, Mth.floor(z) >> 4);
        }
    }

    /** Null is left to the method behind the gate. */
    public static void at(@Nullable final LevelAccessor level, @Nullable final Location location) {
        if (location != null) {
            at(level, location.getX(), location.getZ());
        }
    }

    public static void at(@Nullable final LevelAccessor level, @Nullable final Position position) {
        if (position != null) {
            at(level, position.x(), position.z());
        }
    }

    public static void chunk(final LevelAccessor level, final int chunkX, final int chunkZ) {
        if (Areas.isAsking() && isLane()) {
            chunkNow(level, chunkX, chunkZ);
        }
    }

    public static void box(final LevelAccessor level, final double minX, final double minZ, final double maxX, final double maxZ) {
        if (Areas.isAsking() && isLane() && level instanceof final Level real) {
            Lane.reach(real, new AABB(minX, 0.0, minZ, maxX, 0.0, maxZ));
        }
    }

    public static void box(final LevelAccessor level, @Nullable final BoundingBox box) {
        if (box != null) {
            box(level, box.getMinX(), box.getMinZ(), box.getMaxX(), box.getMaxZ());
        }
    }

    /** Everything within a distance of a place. */
    public static void around(final LevelAccessor level, final double x, final double z, final double range) {
        if (Areas.isAsking()) {
            box(level, x - range, z - range, x + range, z + range);
        }
    }

    public static void around(final LevelAccessor level, @Nullable final Location center, final double range) {
        if (center != null) {
            around(level, center.getX(), center.getZ(), range);
        }
    }

    public static void around(final LevelAccessor level, @Nullable final Position center, final double range) {
        if (center != null) {
            around(level, center.x(), center.z(), range);
        }
    }

    /** A state without a snapshot is the block entity itself. */
    public static void live(final CraftBlockEntityState<?> state) {
        if (Areas.isAsking() && state.snapshotDisabled && isLane()) {
            blockNow(state.weft$tileEntity());
        }
    }

    /** For lists of everything in a level, and before a value of the level is written that turns read. */
    public static void level(@Nullable final LevelAccessor level) {
        if (Areas.isAsking() && isLane() && level instanceof final Level real && !Lane.makes(real)) {
            Lane.reach(real);
        }
    }

    /** Before something of the whole server is written that turns read. */
    public static void everything() {
        if (Areas.isAsking() && isLane()) {
            Lane.reachEverything();
        }
    }

    /** Whoever can change what is in there rests: the owner, and for an inventory of a plugin those who have it open. */
    public static void container(@Nullable final Container container) {
        if (Areas.isAsking() && isLane()) {
            containerNow(container);
        }
    }

    public static void merchant(@Nullable final Merchant merchant) {
        if (Areas.isAsking() && isLane()) {
            merchantNow(merchant);
        }
    }

    /** For an object that does not know to whom it belongs. */
    public static long stamp() {
        if (Areas.isAsking()) {
            final Here here = Here.orNull();
            if (here != null && here.ofAreaThread) {
                return here.stamp; // for the listeners that it is about to call
            }
        }
        return turn;
    }

    /** @param stamp from {@link #stamp} when the object was made, or 0 if nobody else has what is in it */
    public static void stamped(final long stamp) {
        if (Areas.isAsking() && stamp != 0L && stamp != turn && stamp != caller && isLane()) {
            LaneStats.stale();
            Lane.reachEverything();
        }
    }

    // ---- for plugins that go around the API, see PluginClasses

    /** The first line of a method of a plugin that uses classes of the server. */
    public static void serverClasses() {
        if (Areas.isAsking() && isLane()) {
            LaneStats.exact();
            Lane.reachEverything();
        }
    }

    /** The first line of such a method in a class that extends one of the server: that object is what the method is about. */
    public static void extended(final Object object) {
        if (Areas.isAsking() && isLane()) {
            targetNow(object, false);
        }
    }

    /** Before a plugin uses a member by reflection. */
    public static void reflect(@Nullable final Member member, @Nullable final Object object) {
        if (Areas.isAsking() && member != null && isLane()) {
            final String owner = member.getDeclaringClass().getName();
            if (owner.startsWith("net.minecraft.") || owner.startsWith("org.bukkit.craftbukkit.") || owner.startsWith("ca.spottedleaf.moonrise.")) {
                targetNow(object, !owner.startsWith("org.bukkit.craftbukkit.") && !owner.startsWith("net.minecraft.network.") && !owner.startsWith("net.minecraft.resources.") && !owner.startsWith("net.minecraft.nbt.") && !owner.startsWith("net.minecraft.core."));
            }
        }
    }

    /** Before a plugin uses a method handle, a variable handle or {@code Unsafe}, for each object that it gives to it. */
    public static void handle(@Nullable final Object object) {
        if (Areas.isAsking() && object != null && isLane()) {
            if (object instanceof final Object[] arguments) {
                if (arguments.length < 256) {
                    for (final Object argument : arguments) {
                        if (argument != null) {
                            handleNow(argument);
                        }
                    }
                }
            } else {
                handleNow(object);
            }
        }
    }

    private static void handleNow(final Object object) {
        if (object instanceof CraftEntity || PluginClasses.OF_AREAS.get(object.getClass())) {
            targetNow(object, true);
        }
    }

    // ---- while areas run

    /** @param otherwise whether everything has to rest if nobody can tell whose this is */
    private static void targetNow(@Nullable final Object object, final boolean otherwise) {
        switch (object) {
            case final Entity entity -> Lane.reach(entity);
            case final CraftEntity entity -> Lane.reach(entity.getHandleRaw());
            case final BlockEntity block -> blockNow(block);
            case final Level level -> Lane.reach(level);
            case final Inventory inventory -> Lane.reach(inventory.player);
            case final net.minecraft.world.level.chunk.LevelChunk chunk -> Lane.reachPlace(chunk.level, chunk.getPos().x, chunk.getPos().z);
            case null, default -> {
                if (otherwise) {
                    LaneStats.exact();
                    Lane.reachEverything();
                }
            }
        }
    }

    private static boolean isLane() {
        final Here here = Here.orNull();
        return here != null && !here.ofAreaThread;
    }

    private static void chunkNow(final LevelAccessor level, final int chunkX, final int chunkZ) {
        if (level instanceof final Level real) { // otherwise a region that is being generated, which nobody else has
            Lane.reachPlace(real, chunkX, chunkZ);
        }
    }

    private static void containerNow(@Nullable final Container container) {
        switch (container) {
            case null -> {
            }
            case final Inventory inventory -> Lane.reach(inventory.player);
            case final BlockEntity block -> blockNow(block);
            case final Entity entity -> Lane.reach(entity);
            case final CompoundContainer both -> {
                containerNow(both.container1);
                containerNow(both.container2);
            }
            case final MerchantContainer trade -> {
                merchantNow(trade.weft$merchant());
                viewers(container.getViewers());
            }
            case final PaperInventoryCustomHolderContainer holder -> containerNow(holder.weft$delegate());
            default -> {
                final InventoryHolder owner = container.getOwner();
                if (owner instanceof final CraftEntity entity) {
                    Lane.reach(entity.getHandleRaw());
                } else if (owner instanceof final CraftBlockEntityState<?> state) {
                    blockNow(state.weft$tileEntity());
                } else if (owner instanceof final BlockState state && state.isPlaced()) {
                    chunkNow(((org.bukkit.craftbukkit.CraftWorld)state.getWorld()).getHandle(), state.getX() >> 4, state.getZ() >> 4);
                }
                viewers(container.getViewers());
            }
        }
    }

    private static void viewers(@Nullable final List<HumanEntity> viewers) {
        if (viewers != null) {
            for (int i = 0; i < viewers.size(); ++i) {
                Lane.reach(((CraftEntity)viewers.get(i)).getHandleRaw());
            }
        }
    }

    private static void blockNow(final BlockEntity block) {
        if (block.getLevel() != null) {
            Lane.reach(block.getLevel(), block.getBlockPos());
        } else if (block instanceof final Container container) { // the inventory of a plugin, or a copy
            viewers(container.getViewers());
        }
    }

    private static void merchantNow(@Nullable final Merchant merchant) {
        if (merchant instanceof final Entity entity) {
            Lane.reach(entity);
        } else if (merchant != null && merchant.getTradingPlayer() != null) {
            Lane.reach(merchant.getTradingPlayer());
        }
    }
}
