package weft.skript.code.ch.njol.skript.expressions;

import java.util.Iterator;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import weft.compat.ClassTemplate.Replace;
import weft.skript.Everybody;
import weft.skript.Near;
import weft.skript.SkriptPatches;
import weft.skript.code.ch.njol.skript.Skript;
import weft.skript.code.ch.njol.skript.entity.SimpleEntityData;
import weft.skript.code.ch.njol.skript.lang.Expression;
import weft.skript.code.ch.njol.skript.lang.Literal;

/** "all players within 10 of ...": the server is only asked for players, and their distance is taken without an object for each. "all players" is kept. */
public class ExprEntities {

    Expression<?> types;
    private Expression<Number> radius;
    private Expression<Location> center;
    private boolean isUsingRadius;
    private boolean isUsingCuboid;
    private Expression<?> worldsOrChunks;
    private Class<? extends Entity> returnType;

    private native Entity[] weft$get(Event event);

    /** Whoever asks for this gets a copy from the methods of the class above. */
    @Replace
    protected Entity[] get(final Event event) {
        if (this.returnType == Player.class && this.worldsOrChunks == null && !this.isUsingRadius && !this.isUsingCuboid && this.types instanceof Literal<?> && SkriptPatches.NEAR.on()) {
            final Entity[] all = Everybody.get();
            if (all != null) {
                return all;
            }
        }
        return this.weft$get(event);
    }

    private native Iterator<? extends Entity> weft$iterator(Event event);

    @Replace
    public Iterator<? extends Entity> iterator(final Event event) {
        if (!this.isUsingRadius || !SkriptPatches.NEAR.on() || !(this.types instanceof Literal<?>)) {
            return this.weft$iterator(event);
        }
        final Object[] types = this.types.getAll(event);
        if (types.length == 0) {
            return this.weft$iterator(event);
        }
        for (final Object type : types) {
            if (type == null || type.getClass() != SimpleEntityData.class || !((SimpleEntityData) type).weft$isPlayer()) {
                return this.weft$iterator(event);
            }
        }
        final Location location = this.center.getSingle(event);
        if (location == null) {
            return null;
        }
        final Number number = this.radius.getSingle(event);
        if (number == null) {
            return null;
        }
        final double radius = number.doubleValue();
        if (location.getWorld() == null) {
            return null;
        }
        final Iterator<Entity> players = Near.players(location, radius, radius * radius * Skript.EPSILON_MULT);
        return players == null ? this.weft$iterator(event) : players;
    }
}
