package weft.skript.compile;

import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Damageable;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.vehicle.VehicleDamageEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.event.vehicle.VehicleEvent;

/** What some of Skript's expressions do, without an array for the one value. Null stands for no value. Called by the code of {@link More}. */
public final class Values {

    private Values() {
    }

    public static Object attacker(final Event event) {
        if (event instanceof final EntityDamageByEntityEvent damage) {
            final Entity by = damage.getDamager();
            return by instanceof final Projectile projectile ? projectile.getShooter() instanceof final Entity shooter ? shooter : null : by;
        }
        if (event instanceof final EntityDeathEvent death) {
            return attacker(death.getEntity().getLastDamageCause());
        }
        if (event instanceof final VehicleDamageEvent damage) {
            return damage.getAttacker();
        }
        return event instanceof final VehicleDestroyEvent destroyed ? destroyed.getAttacker() : null;
    }

    public static Object attacked(final Event event) {
        if (event instanceof final EntityEvent of) {
            return of instanceof final ProjectileHitEvent hit ? hit.getHitEntity() : of.getEntity();
        }
        return event instanceof final VehicleEvent of ? of.getVehicle() : null;
    }

    public static Object finalDamage(final Event event) {
        return event instanceof final EntityDamageEvent damage ? (Object) (damage.getFinalDamage() / 2) : null;
    }

    public static Object damage(final Event event) {
        if (event instanceof final EntityDamageEvent damage) {
            return damage.getDamage() / 2;
        }
        if (event instanceof final VehicleDamageEvent damage) {
            return damage.getDamage();
        }
        return event instanceof final PlayerItemDamageEvent damage ? (Object) damage.getDamage() : null;
    }

    public static Object health(final Object of) {
        if (of == null) {
            return null;
        }
        final Damageable entity = (Damageable) of;
        return entity.isDead() ? 0.0 : entity.getHealth() / 2;
    }

    public static Object world(final Object of) {
        if (of instanceof final Entity entity) {
            return entity.getWorld();
        }
        if (of instanceof final Location location) {
            return location.getWorld();
        }
        return of instanceof final Chunk chunk ? chunk.getWorld() : null;
    }

    /** {@link Code#OTHER} if they are in two worlds. */
    public static Object distance(final Object from, final Object to) {
        if (from == null || to == null) {
            return null;
        }
        final Location one = (Location) from;
        final Location other = (Location) to;
        return one.getWorld() != other.getWorld() ? Code.OTHER : (Object) one.distance(other);
    }

    public static boolean cancelled(final Event event) {
        return event instanceof final Cancellable cancellable && cancellable.isCancelled();
    }

    public static boolean chance(final Object chance, final boolean percent, final boolean failed) {
        if (chance == null) {
            return false;
        }
        final double limit = ((Number) chance).doubleValue();
        return Math.random() < (percent ? limit / 100 : limit) != failed;
    }

    public static boolean permitted(final Object sender, final String permission) {
        return sender != null && ((CommandSender) sender).hasPermission(permission);
    }
}
