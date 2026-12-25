package weft.compat.grim.loops.ac.grim.grimac.utils.latency;

import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.compat.grim.Loops;
import weft.compat.grim.loops.ac.grim.grimac.shaded.fastutil.ints.Int2ObjectOpenHashMap;
import weft.compat.grim.loops.ac.grim.grimac.utils.data.packetentity.PacketEntity;

public class CompensatedEntities {

    public final Int2ObjectOpenHashMap<PacketEntity> entityMap = null;

    public native PacketEntity getEntity(int entity);

    private native void weft$tick();

    /** The first of several loops over all entities for one movement of the player. */
    @Replace
    public void tick() {
        if (Loops.AHEAD.on() && this.entityMap.size() >= Loops.FEW) {
            this.weft$ahead();
        }
        this.weft$tick();
    }

    @Add
    private void weft$ahead() {
        int seen = 0;
        for (final PacketEntity entity : this.entityMap.values()) {
            seen += entity.weft$ahead(false);
        }
        Loops.seen = seen;
    }
}
