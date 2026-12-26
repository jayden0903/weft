package weft.state;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.redstone.RedstoneWireTurbo;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.RedStoneWireBlock;
import org.bukkit.TreeType;
import weft.MainEpoch;

/**
 * What code far down in a call tells code further up, or the other way round. In Paper these are static fields, which is only right for one
 * thread.
 *
 * <p>Each tick thread has its own ({@code TickThread.weft$turnState}). While one thread does everything, all is in {@link #MAIN}. While the server thread runs code of a
 * plugin for another thread, it has to use that thread's, so that the listener finds what the turn has begun: {@link #lend}.</p>
 */
public final class TurnState {

    private static final TurnState MAIN = new TurnState();

    /** Hoppers: the listeners have not looked at the item of the last event, so the next items of the same move need no event. */
    public boolean skipPull;
    public boolean skipPush;
    /** Hoppers: the change of the inventory is reported once at the end. */
    public boolean ignoreBlockEntityUpdates;
    /** Redstone wire asks for the power of its neighbours without other wires. */
    public boolean wiresAreSilent;
    /** What has grown. */
    @Nullable
    public TreeType treeType;
    /** The sign that was just placed and has to be opened if nobody cancels it. */
    @Nullable
    public BlockPos openSign;
    /** What the event for an emptied bucket has left. */
    @Nullable
    public ItemStack itemLeftInHand;
    /** The sculk catalyst from which something spreads. */
    @Nullable
    public BlockPos spreadSource;
    /** The level for whose new chunk this turn runs block populators: only what they change does not tell its neighbours. */
    @Nullable
    public net.minecraft.world.level.Level populates;
    /** Whether block states are made without a snapshot. Null: as {@code CraftBlockEntityState.DISABLE_SNAPSHOT} says. */
    @Nullable
    public Boolean withoutSnapshot;

    /** Eigencraft's memory for one net of wires. */
    @Nullable
    private RedstoneWireTurbo turbo;
    /** The area that this thread runs. */
    @Nullable
    public AreaState area;
    /** {@link #epoch} when {@code WorldGate} compared the listeners for the last time. */
    public int comparedAt;

    // see MainEpoch, only while the tables are shared
    private int round;
    private int epoch;
    private int foreignEpoch;

    // the last dispenser behaviour that has reported whether it did something
    @Nullable
    private Object dispensed;
    private boolean success;

    // the conditions with the range of the last sensor
    @Nullable
    private SensorRange sensors;

    public static TurnState now() {
        return Shared.isShared() && Thread.currentThread() instanceof final TickThread thread ? thread.weft$turnState : MAIN;
    }

    /**
     * For the server thread, before it runs something for the thread that this belongs to.
     *
     * @return its own, to be given to {@link #takeBack} afterwards in every case
     */
    public TurnState lend() {
        final TickThread thread = (TickThread)Thread.currentThread();
        final TurnState own = thread.weft$turnState;
        thread.weft$turnState = this;
        return own;
    }

    public static void takeBack(final TurnState own) {
        ((TickThread)Thread.currentThread()).weft$turnState = own;
    }

    public RedstoneWireTurbo turbo(final RedStoneWireBlock wire) {
        if (this.turbo == null) {
            this.turbo = new RedstoneWireTurbo(wire);
        }
        return this.turbo;
    }

    /** {@link MainEpoch#now} for this turn. */
    public int epoch() {
        if (this.round != Shared.round()) {
            this.foreignCode();
        }
        return this.epoch;
    }

    public int foreignEpoch() {
        this.epoch();
        return this.foreignEpoch;
    }

    public void foreignCode() {
        this.round = Shared.round();
        this.epoch = this.foreignEpoch = MainEpoch.next();
    }

    public void countedMob() {
        this.epoch();
        this.epoch = MainEpoch.next();
    }

    static boolean onServerThread() {
        return Thread.currentThread() == MinecraftServer.getServer().serverThread;
    }

    public void dispensed(final Object behavior, final boolean success) {
        this.dispensed = behavior;
        this.success = success;
    }

    /** @param otherwise if this behaviour has not reported anything */
    public boolean hasDispensed(final Object behavior, final boolean otherwise) {
        return this.dispensed == behavior ? this.success : otherwise;
    }

    public void sensorRange(final double range) {
        if (this.sensors == null || this.sensors.range != range) {
            this.sensors = new SensorRange(range);
        }
    }

    public SensorRange sensors() {
        if (this.sensors == null) {
            this.sensors = new SensorRange(16.0);
        }
        return this.sensors;
    }
}
