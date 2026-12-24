package weft.skript.code.ch.njol.skript.entity;

import java.util.List;
import org.bukkit.entity.Entity;
import weft.Verify;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.ClosestType;
import weft.skript.PerClass;
import weft.skript.SkriptPatches;

public class SimpleEntityData {

    public static final class SimpleEntityDataInfo {
        Class<? extends Entity> c;
        boolean isSupertype;
    }

    private static List<SimpleEntityDataInfo> types;
    private SimpleEntityDataInfo simpleInfo;

    @Add
    private static final PerClass weft$closest = new PerClass();

    private native boolean weft$match(Entity entity);

    @Replace
    public boolean match(final Entity entity) {
        if (!SkriptPatches.MATCH.on() || entity == null) {
            return this.weft$match(entity);
        }
        final SimpleEntityDataInfo info = this.simpleInfo;
        final boolean result;
        if (info.isSupertype) {
            result = info.c.isInstance(entity);
        } else {
            final Class<?> type = entity.getClass();
            ClosestType closest = (ClosestType) weft$closest.get(type).value;
            if (closest == null || closest.entries() != types.size()) {
                closest = weft$find(type);
            }
            result = info.c == closest.type();
        }
        if (Weft.VERIFY) {
            Verify.check("skript.match", result == this.weft$match(entity), () -> entity + " and " + info.c);
        }
        return result;
    }

    /** Whether it means all players and nothing else. */
    @Add
    public boolean weft$isPlayer() {
        return this.simpleInfo.c == org.bukkit.entity.Player.class;
    }

    /** The loop of Skript's own method. */
    @Add
    private static ClosestType weft$find(final Class<?> type) {
        final int entries = types.size();
        Class<?> closest = null;
        for (final SimpleEntityDataInfo info : types) {
            if (info.c.isAssignableFrom(type) && (closest == null || closest.isAssignableFrom(info.c))) {
                closest = info.c;
            }
        }
        final ClosestType found = new ClosestType(closest, entries);
        weft$closest.get(type).value = found;
        return found;
    }
}
