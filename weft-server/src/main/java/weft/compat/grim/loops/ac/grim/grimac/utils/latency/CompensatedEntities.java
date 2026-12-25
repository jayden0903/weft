package weft.compat.grim.loops.ac.grim.grimac.utils.latency;

import java.util.ArrayList;
import java.util.UUID;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.compat.grim.Crowd;
import weft.compat.grim.Loops;
import weft.compat.grim.loops.ac.grim.grimac.player.GrimPlayer;
import weft.compat.grim.loops.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import weft.compat.grim.loops.ac.grim.grimac.shaded.com.github.retrooper.packetevents.util.Vector3d;
import weft.compat.grim.loops.ac.grim.grimac.shaded.fastutil.ints.Int2ObjectOpenHashMap;
import weft.compat.grim.loops.ac.grim.grimac.shaded.fastutil.objects.ObjectArrayList;
import weft.compat.grim.loops.ac.grim.grimac.shaded.fastutil.objects.ObjectCollection;
import weft.compat.grim.loops.ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox;
import weft.compat.grim.loops.ac.grim.grimac.utils.data.packetentity.PacketEntity;
import weft.compat.grim.loops.ac.grim.grimac.utils.data.packetentity.PacketEntitySelf;
import weft.compat.grim.loops.ac.grim.grimac.utils.data.packetentity.dragon.PacketEntityEnderDragon;

/** Keeps the {@link Crowd} of a player, and gives GrimAC's loops over all entities only those that can matter to them. */
public class CompensatedEntities {

    public final Int2ObjectOpenHashMap<PacketEntity> entityMap = null;
    public PacketEntitySelf self;
    private GrimPlayer player;

    @Add
    private Crowd weft$crowd;
    /** Stays empty. */
    @Add
    private static final ObjectArrayList<PacketEntity> weft$nobody = new ObjectArrayList<>(0);

    public native PacketEntity getEntity(int entity);

    private native void weft$tick();

    private native PacketEntity weft$addEntity(int id, UUID uuid, EntityType type, Vector3d position, float xRot, int data);

    private native void weft$removeEntity(int id);

    /** The first of several loops over all entities for one movement of the player. */
    @Replace
    public void tick() {
        if (!Loops.STEPS.enabled() && Loops.AHEAD.on() && this.entityMap.size() >= Loops.FEW) {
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

    @Replace
    public PacketEntity addEntity(final int id, final UUID uuid, final EntityType type, final Vector3d position, final float xRot, final int data) {
        if (!Loops.STEPS.enabled()) {
            return this.weft$addEntity(id, uuid, type, position, xRot, data);
        }
        final Crowd crowd = this.weft$crowd();
        final PacketEntity before = this.entityMap.get(id);
        final PacketEntity added = this.weft$addEntity(id, uuid, type, position, xRot, data);
        if (added instanceof PacketEntityEnderDragon) {
            this.weft$refill(crowd); // its parts are entities as well
        } else if (added != null) {
            if (before != null) {
                before.weft$leave(crowd);
            }
            added.weft$join(crowd);
        }
        return added;
    }

    @Replace
    public void removeEntity(final int id) {
        if (!Loops.STEPS.enabled()) {
            this.weft$removeEntity(id);
            return;
        }
        final Crowd crowd = this.weft$crowd();
        final PacketEntity before = this.entityMap.get(id);
        this.weft$removeEntity(id);
        if (before instanceof PacketEntityEnderDragon) {
            this.weft$refill(crowd);
        } else if (before != null) {
            before.weft$leave(crowd);
        }
    }

    /** All entities of the map. GrimAC empties it when the player comes into another world, and that is seen here. */
    @Add
    private Crowd weft$crowd() {
        Crowd crowd = this.weft$crowd;
        if (crowd == null) {
            this.weft$crowd = crowd = new Crowd();
        }
        if (crowd.size() != this.entityMap.size()) {
            this.weft$refill(crowd);
        }
        return crowd;
    }

    @Add
    private void weft$refill(final Crowd crowd) {
        for (int i = crowd.size() - 1; i >= 0; --i) {
            ((PacketEntity) crowd.member(i)).weft$part();
        }
        crowd.clear();
        for (final PacketEntity entity : this.entityMap.values()) {
            entity.weft$join(crowd);
        }
    }

    @Add
    public void weft$carries() {
        if (this.weft$crowd != null) {
            this.weft$crowd.carries = true;
        }
    }

    /** In place of all, for the loop that moves passengers with whatever they ride on: all or none. */
    @Add
    public ObjectCollection<PacketEntity> weft$carrying() {
        final Crowd crowd = this.weft$crowd();
        if (!crowd.carries) {
            if (Weft.VERIFY) {
                Loops.checkNobody(this.weft$anyCarries(crowd));
            }
            return weft$nobody;
        }
        if (this.weft$anyCarries(crowd)) {
            return this.entityMap.values();
        }
        crowd.carries = false;
        return weft$nobody;
    }

    @Add
    private boolean weft$anyCarries(final Crowd crowd) {
        for (int i = crowd.size() - 1; i >= 0; --i) {
            if (!((PacketEntity) crowd.member(i)).passengers.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /** In place of all, for the loop that lets each take its next step: those that do more than that. The others take it when it is needed. */
    @Add
    public ObjectCollection<PacketEntity> weft$moving(final boolean reliable) {
        final Crowd crowd = this.weft$crowd();
        PacketEntity vehicle = this.self.getRiding();
        if (vehicle != null) {
            if (!this.player.vehicleData.lastDummy && crowd.has(vehicle, vehicle.weft$place())) {
                vehicle.weft$leaveOut(crowd); // it is put where it is, and takes no step
            } else {
                vehicle = null;
            }
        }
        crowd.step(reliable);
        if (Weft.VERIFY) {
            for (int i = crowd.size() - 1; i >= 0; --i) {
                final PacketEntity entity = (PacketEntity) crowd.member(i);
                if (entity != vehicle) {
                    entity.weft$verifyStep(reliable, (crowd.steps() + i & 15) == 0);
                }
            }
        }
        return weft$list(crowd.odd, vehicle);
    }

    /** In place of all, for loops that only want boats, shulkers and happy ghasts. */
    @Add
    public ObjectCollection<PacketEntity> weft$hard() {
        return weft$list(this.weft$crowd().hard, null);
    }

    @Add
    private static ObjectCollection<PacketEntity> weft$list(final ArrayList<Object> some, final PacketEntity another) {
        final int size = some.size();
        if (size == 0 && another == null) {
            return weft$nobody;
        }
        final ObjectArrayList<PacketEntity> list = new ObjectArrayList<>(size + 1);
        boolean there = another == null;
        for (int i = 0; i < size; ++i) {
            final PacketEntity entity = (PacketEntity) some.get(i);
            list.add(entity);
            there |= entity == another;
        }
        if (!there) {
            list.add(another);
        }
        return list;
    }

    /** In place of all, for the loop that counts those that touch the player: without those that are too far away for it. */
    @Add
    public ObjectCollection<PacketEntity> weft$near(final SimpleCollisionBox box) {
        final Crowd crowd = this.weft$crowd();
        ObjectArrayList<PacketEntity> list = null;
        int from = 0;
        for (int place; (place = crowd.near(from, box.minX, box.maxX, box.minZ, box.maxZ)) >= 0; from = place + 1) {
            if (list == null) {
                list = new ObjectArrayList<>(8);
            }
            list.add((PacketEntity) crowd.member(place));
        }
        if (Weft.VERIFY) {
            int touching = 0, listed = 0;
            for (final PacketEntity entity : this.entityMap.values()) {
                touching += box.isCollided(entity.getPossibleCollisionBoxes()) ? 1 : 0;
            }
            for (int i = 0; list != null && i < list.size(); ++i) {
                listed += box.isCollided(list.get(i).getPossibleCollisionBoxes()) ? 1 : 0;
            }
            Loops.checkNear(listed, touching);
        }
        return list == null ? weft$nobody : list;
    }
}
