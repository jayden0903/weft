package weft.skript;

import ca.spottedleaf.moonrise.patches.chunk_system.level.ChunkSystemLevel;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.Entity;
import org.bukkit.util.BoundingBox;
import weft.Verify;
import weft.Weft;
import weft.skript.compile.Code;

/**
 * The players around a place, in the order in which the server lists them among all entities there. As with Skript, whether one
 * is near enough is asked when it is its turn: the lines of the loop may have moved it.
 */
public final class Near implements Iterator<Entity> {

    private final List<net.minecraft.world.entity.Entity> found;
    private final Location center;
    private final World world;
    private final double most;
    private int at;
    private Entity next;

    private Near(final List<net.minecraft.world.entity.Entity> found, final Location center, final double most) {
        this.found = found;
        this.center = center;
        this.world = center.getWorld();
        this.most = most;
    }

    /** Null if only the server itself can tell. */
    public static Iterator<Entity> players(final Location center, final double radius, final double most) {
        if (!(center.getWorld() instanceof final CraftWorld world)) {
            return null;
        }
        final ServerLevel level = world.getHandle();
        final BoundingBox box = BoundingBox.of(center, radius, radius, radius);
        weft.lane.Api.box(level, box);
        org.spigotmc.AsyncCatcher.catchOp("getNearbyEntities");
        final AABB real = new AABB(box.getMinX(), box.getMinY(), box.getMinZ(), box.getMaxX(), box.getMaxY(), box.getMaxZ());
        List<net.minecraft.world.entity.Entity> found = null;
        if (Code.isMain() && !weft.state.Shared.isShared()) {
            final EntityLookup lookup = ((ChunkSystemLevel) level).moonrise$getEntityLookup();
            found = PlayersNear.in(lookup, real);
            if (found != null) {
                weft.area.Gate.searches(lookup, net.minecraft.world.entity.Entity.class, real);
            }
        }
        if (found == null) {
            found = level.getEntities((net.minecraft.world.entity.Entity) null, real, entity -> entity instanceof Player);
        }
        if (Weft.VERIFY) {
            verify(new Near(found, center, most), world.getNearbyEntities(center, radius, radius, radius));
        }
        return new Near(found, center, most);
    }

    private static void verify(final Near near, final Iterable<Entity> all) {
        final List<Entity> mine = new ArrayList<>();
        near.forEachRemaining(mine::add);
        final List<Entity> usual = new ArrayList<>();
        for (final Entity entity : all) {
            if (entity.getLocation().distanceSquared(near.center) <= near.most && entity instanceof org.bukkit.entity.Player) {
                usual.add(entity);
            }
        }
        Verify.check("skript.near", mine.equals(usual), () -> mine + " instead of " + usual);
    }

    private static double square(final double value) {
        return value * value;
    }

    @Override
    public boolean hasNext() {
        while (this.next == null && this.at < this.found.size()) {
            final net.minecraft.world.entity.Entity entity = this.found.get(this.at++);
            final Entity bukkit = entity.getBukkitEntity();
            final double distance;
            if (entity.level().getWorld() == this.world && this.center.getWorld() == this.world) {
                weft.lane.Api.entity(entity);
                distance = square(entity.getX() - this.center.getX()) + square(entity.getY() - this.center.getY()) + square(entity.getZ() - this.center.getZ());
            } else {
                // says so in its own words
                distance = bukkit.getLocation().distanceSquared(this.center);
            }
            if (!(distance > this.most)) {
                this.next = bukkit;
            }
        }
        return this.next != null;
    }

    @Override
    public Entity next() {
        if (!this.hasNext()) {
            throw new NoSuchElementException();
        }
        final Entity next = this.next;
        this.next = null;
        return next;
    }
}
