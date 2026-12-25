package weft.compat.grim.loops.ac.grim.grimac.utils.data.interpolation;

import java.util.ArrayList;
import weft.compat.ClassTemplate.Add;
import weft.compat.grim.Loops;
import weft.compat.grim.loops.ac.grim.grimac.player.GrimPlayer;
import weft.compat.grim.loops.ac.grim.grimac.utils.data.packetentity.PacketEntity;

public final class EntityMovementTransaction implements Runnable {

    private GrimPlayer player;
    private int entityId;

    @Override
    public native void run();

    /** Before all these are run: looks at the entities they are about, see {@link Loops#seen}. */
    @Add
    public static void weft$ahead(final ArrayList<Runnable> due) {
        final int count = due.size();
        if (count < Loops.FEW || !Loops.AHEAD.on()) {
            return;
        }
        final Object[] entities = new Object[count];
        for (int i = 0; i < count; ++i) {
            if (due.get(i) instanceof final EntityMovementTransaction move) {
                entities[i] = move.player.compensatedEntities.getEntity(move.entityId);
            }
        }
        int seen = 0;
        for (int i = 0; i < count; ++i) {
            if (entities[i] instanceof final PacketEntity entity) {
                seen += entity.weft$ahead(true);
            }
        }
        Loops.seen = seen;
    }
}
