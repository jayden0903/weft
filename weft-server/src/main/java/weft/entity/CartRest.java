package weft.entity;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Minecart;
import net.minecraft.world.entity.vehicle.MinecartChest;
import net.minecraft.world.entity.vehicle.MinecartHopper;
import net.minecraft.world.entity.vehicle.MinecartSpawner;
import net.minecraft.world.entity.vehicle.OldMinecartBehavior;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.PoweredRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.event.vehicle.VehicleUpdateEvent;
import weft.Switch;

/**
 * Minecarts that stand still. Their turn puts them half a pixel down and up again, reads the rail five times, asks for others to
 * push, and leaves everything as it was. If a turn has done that, the next one does the same as long as nothing it looks at is
 * different: the place and the blocks ({@link Surroundings}), the settings of the level ({@link WorldGate}), who is near
 * ({@link Crowd}), and the values of the cart itself.
 *
 * <p>State of the kind "a cache that is right for its key", in fields of the cart. Written only after a turn of the original code.</p>
 */
public final class CartRest {

    public static final Switch SWITCH = Switch.of("cartrest", true, DataMirror.SWITCH); // which tells of each change of the entity data

    /** {@code OldMinecartBehavior.pushAndPickupEntities} looks that far to each side. */
    private static final double REACH = 0.2F + 1.0E-6;
    /** Gravity pulls a cart down by less than that before the ground stops it. */
    private static final double PULL = 0.05;

    static {
        WorldGate.watch(VehicleUpdateEvent.getHandlerList());
        WorldGate.watch(VehicleMoveEvent.getHandlerList());
    }

    private CartRest() {
    }

    /** Whether {@code AbstractMinecart.tick} would change nothing. */
    public static boolean isAtRest(final AbstractMinecart cart) {
        return cart.weft$restMovement != null && cart.weft$restMovement == cart.getDeltaMovement() && cart.weft$quiet && SWITCH.on()
            && cart.weft$isUnhindered() && cart.getYRot() == cart.weft$restYaw && cart.getXRot() == 0.0F && cart.onGround == cart.weft$restOnGround
            && cart.level() instanceof final ServerLevel level && cart.weft$restGate == WorldGate.of(level)
            && Surroundings.knows(cart, Surroundings.RESTS)
            && cart.weft$crowd != null && cart.weft$crowd.isAlone(cart, cart.weft$restX, cart.weft$restY, cart.weft$restZ, cart.weft$restCells);
    }

    /**
     * Before a turn of the original code. Returns what {@link #learn} needs, or 0 if the cart does not stand still.
     */
    public static long observe(final AbstractMinecart cart) {
        cart.weft$restMovement = null;
        final Vec3 movement = cart.getDeltaMovement();
        if (movement.x != 0.0 || movement.z != 0.0 || !SWITCH.on() || !Surroundings.SWITCH.on() || !(cart.level() instanceof final ServerLevel level)
            || !cart.weft$isUnhindered() || !hasPlainTurn(cart) || Fluids.observe(cart) < 0) {
            return 0L;
        }
        cart.weft$quiet = true;
        cart.weft$restGate = WorldGate.of(level);
        return 1L << 32 | Surroundings.changes(cart) & 0xFFFFFFFFL;
    }

    private static boolean hasPlainTurn(final AbstractMinecart cart) {
        final Class<?> type = cart.getClass();
        return (type == Minecart.class || type == MinecartChest.class || type == MinecartSpawner.class || type == MinecartHopper.class)
            && cart.getBehavior().getClass() == OldMinecartBehavior.class
            && VehicleUpdateEvent.getHandlerList().getRegisteredListeners().length == 0 && VehicleMoveEvent.getHandlerList().getRegisteredListeners().length == 0;
    }

    /** After the turn, with the values from before it. */
    public static void learn(final AbstractMinecart cart, final long observed, final Vec3 position, final AABB box, final Vec3 movement, final float yaw, final float pitch, final float moveDist) {
        final Vec3 after = cart.getDeltaMovement();
        if (!cart.weft$quiet || pitch != 0.0F || cart.getXRot() != 0.0F || cart.getYRot() != yaw || cart.moveDist != moveDist || !after.equals(movement)
            || !cart.position().equals(position) || !cart.getBoundingBox().equals(box) || cart.isRemoved() || cart.isOnFire() || !cart.weft$isUnhindered() || cart.horizontalCollision
            || (int) observed != Surroundings.changes(cart)
            // the turn must not have done anything with the blocks around either
            || (Surroundings.facts(cart) & (Surroundings.PASSIVE | Surroundings.FLUIDS)) != (Surroundings.PASSIVE | Surroundings.FLUIDS)
            || cart.onGround && !Rest.isPlainBelow(cart) || !isPlainRail(cart.level().getBlockState(cart.getCurrentBlockPosOrRailBelow()))) {
            return;
        }
        cart.weft$restX = Crowd.cell(box.minX - REACH);
        cart.weft$restY = Crowd.cell(box.minY - PULL);
        cart.weft$restZ = Crowd.cell(box.minZ - REACH);
        cart.weft$restCells = Crowd.cells(cart.weft$restX, cart.weft$restY, cart.weft$restZ, Crowd.cell(box.maxX + REACH), Crowd.cell(box.maxY), Crowd.cell(box.maxZ + REACH));
        cart.weft$restYaw = yaw;
        cart.weft$restOnGround = cart.onGround;
        cart.weft$restMovement = after;
        Surroundings.remember(cart, Surroundings.RESTS);
    }

    /**
     * A rail with power pushes the cart away from a block that conducts, and a shulker box does so only while it is closed, which
     * no block change tells. An activator rail does something to some carts.
     */
    private static boolean isPlainRail(final BlockState state) {
        return !state.is(Blocks.ACTIVATOR_RAIL) && !(state.is(Blocks.POWERED_RAIL) && state.getValue(PoweredRailBlock.POWERED));
    }
}
