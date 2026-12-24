package weft.compat.protocollib;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.phys.Vec3;
import weft.net.Tape;

/** What the encoder writes of one of the six packets for entities that move, as it was at one moment. */
public final class Move implements Seen {

    private static final VarHandle ENTITY = field(ClientboundMoveEntityPacket.class, "entityId", int.class);
    private static final VarHandle Y_ROT = field(ClientboundMoveEntityPacket.class, "yRot", byte.class);
    private static final VarHandle X_ROT = field(ClientboundMoveEntityPacket.class, "xRot", byte.class);
    private static final VarHandle HEAD_ENTITY = field(ClientboundRotateHeadPacket.class, "entityId", int.class);
    private static final VarHandle HEAD_ROT = field(ClientboundRotateHeadPacket.class, "yHeadRot", byte.class);
    private static final VarHandle MOTION_ENTITY = field(ClientboundSetEntityMotionPacket.class, "id", int.class);
    private static final VarHandle MOTION_X = field(ClientboundSetEntityMotionPacket.class, "xa", int.class);
    private static final VarHandle MOTION_Y = field(ClientboundSetEntityMotionPacket.class, "ya", int.class);
    private static final VarHandle MOTION_Z = field(ClientboundSetEntityMotionPacket.class, "za", int.class);

    /** In the order of the constants in {@link Tape}. */
    static final Class<?>[] CLASSES = {
        ClientboundMoveEntityPacket.Pos.class, ClientboundMoveEntityPacket.Rot.class, ClientboundMoveEntityPacket.PosRot.class,
        ClientboundRotateHeadPacket.class, ClientboundSetEntityMotionPacket.class, ClientboundEntityPositionSyncPacket.class
    };

    public final int kind;
    public int id;
    public int x;
    public int y;
    public int z;
    public byte yRot; // or of the head
    public byte xRot;
    public boolean onGround;
    public Vec3 position; // the rest: only for Tape.SYNC
    public Vec3 delta;
    public float yRotExact;
    public float xRotExact;

    private static VarHandle field(final Class<?> owner, final String name, final Class<?> type) {
        try {
            return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).findVarHandle(owner, name, type);
        } catch (final ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    Move(final int kind) {
        this.kind = kind;
    }

    /** @return -1 if it is not one of these packets */
    static int kind(final Packet<?> packet) {
        final Class<?> type = packet.getClass();
        for (int i = 0; i < CLASSES.length; ++i) {
            if (type == CLASSES[i]) {
                return i;
            }
        }
        return -1;
    }

    // Weft start - quiet
    /** The number of the entity in one of these packets. */
    static int entityId(final int kind, final Packet<?> packet) {
        return switch (kind) {
            case Tape.HEAD_ROT -> (int) HEAD_ENTITY.get((ClientboundRotateHeadPacket) packet);
            case Tape.MOTION -> (int) MOTION_ENTITY.get((ClientboundSetEntityMotionPacket) packet);
            case Tape.SYNC -> ((ClientboundEntityPositionSyncPacket) packet).id();
            default -> (int) ENTITY.get((ClientboundMoveEntityPacket) packet);
        };
    }
    // Weft end - quiet

    @Override
    public void read(final Packet<?> packet) {
        switch (this.kind) {
            case Tape.POS, Tape.ROT, Tape.POS_ROT -> {
                final ClientboundMoveEntityPacket move = (ClientboundMoveEntityPacket) packet;
                this.id = (int) ENTITY.get(move);
                this.x = move.getXa();
                this.y = move.getYa();
                this.z = move.getZa();
                this.yRot = (byte) Y_ROT.get(move);
                this.xRot = (byte) X_ROT.get(move);
                this.onGround = move.isOnGround();
            }
            case Tape.HEAD_ROT -> {
                final ClientboundRotateHeadPacket head = (ClientboundRotateHeadPacket) packet;
                this.id = (int) HEAD_ENTITY.get(head);
                this.yRot = (byte) HEAD_ROT.get(head);
            }
            case Tape.MOTION -> {
                final ClientboundSetEntityMotionPacket motion = (ClientboundSetEntityMotionPacket) packet;
                this.id = (int) MOTION_ENTITY.get(motion);
                this.x = (int) MOTION_X.get(motion);
                this.y = (int) MOTION_Y.get(motion);
                this.z = (int) MOTION_Z.get(motion);
            }
            default -> {
                final ClientboundEntityPositionSyncPacket sync = (ClientboundEntityPositionSyncPacket) packet;
                final PositionMoveRotation values = sync.values();
                this.id = sync.id();
                this.position = copy(values.position());
                this.delta = copy(values.deltaMovement());
                this.yRotExact = values.yRot();
                this.xRotExact = values.xRot();
                this.onGround = sync.onGround();
            }
        }
    }

    private static Vec3 copy(final Vec3 vector) {
        return new Vec3(vector.x, vector.y, vector.z);
    }

    @Override
    public void write(final Tape tape, final weft.net.Roster roster, final weft.net.Audience audience) {
        tape.writeSeen(roster, audience, this);
    }

    /** Whether the encoder would write the same. */
    @Override
    public boolean sameAs(final Packet<?> packet) {
        switch (this.kind) {
            case Tape.HEAD_ROT -> {
                final ClientboundRotateHeadPacket head = (ClientboundRotateHeadPacket) packet;
                return this.yRot == (byte) HEAD_ROT.get(head) && this.id == (int) HEAD_ENTITY.get(head);
            }
            case Tape.POS, Tape.ROT, Tape.POS_ROT -> {
                final ClientboundMoveEntityPacket move = (ClientboundMoveEntityPacket) packet;
                return this.id == (int) ENTITY.get(move) && this.x == move.getXa() && this.y == move.getYa() && this.z == move.getZa()
                    && this.yRot == (byte) Y_ROT.get(move) && this.xRot == (byte) X_ROT.get(move) && this.onGround == move.isOnGround();
            }
            case Tape.MOTION -> {
                final ClientboundSetEntityMotionPacket motion = (ClientboundSetEntityMotionPacket) packet;
                return this.id == (int) MOTION_ENTITY.get(motion) && this.x == (int) MOTION_X.get(motion)
                    && this.y == (int) MOTION_Y.get(motion) && this.z == (int) MOTION_Z.get(motion);
            }
            default -> {
                final ClientboundEntityPositionSyncPacket sync = (ClientboundEntityPositionSyncPacket) packet;
                final PositionMoveRotation values = sync.values();
                return this.id == sync.id() && same(this.position, values.position()) && same(this.delta, values.deltaMovement())
                    && same(this.yRotExact, values.yRot()) && same(this.xRotExact, values.xRot()) && this.onGround == sync.onGround();
            }
        }
    }

    private static boolean same(final Vec3 a, final Vec3 b) {
        return Double.doubleToRawLongBits(a.x) == Double.doubleToRawLongBits(b.x) && Double.doubleToRawLongBits(a.y) == Double.doubleToRawLongBits(b.y)
            && Double.doubleToRawLongBits(a.z) == Double.doubleToRawLongBits(b.z);
    }

    private static boolean same(final float a, final float b) {
        return Float.floatToRawIntBits(a) == Float.floatToRawIntBits(b);
    }
}
