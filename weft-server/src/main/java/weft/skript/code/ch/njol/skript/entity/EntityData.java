package weft.skript.code.ch.njol.skript.entity;

import org.bukkit.entity.Entity;

public abstract class EntityData<E extends Entity> {

    public final native boolean isInstance(Entity entity);
}
