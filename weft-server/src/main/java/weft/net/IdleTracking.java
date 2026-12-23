package weft.net;

import ca.spottedleaf.moonrise.common.misc.NearbyPlayers;
import java.util.List;
import java.util.Set;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.phys.Vec3;
import weft.Switch;
import weft.Verify;
import weft.area.Here;

/**
 * The part of a {@link ChunkMap.TrackedEntity} that knows for how many ticks there is nothing to do for the entity as
 * long as it stays as it is: the viewers are the same ({@link TrackedViewers}), and {@link ServerEntity#sendChanges}
 * would only count the tick. Such a call is counted here and passed on before the next real one. So an idle entity costs
 * a look at the entity and at this object, instead of a chain of eight.
 */
public abstract class IdleTracking extends TrackedViewers {

    public static final Switch SWITCH = Switch.of("trackidle", true);

    /** {@code sendChanges} sends the position every so many ticks, moved or not. */
    private static final int FULL_EVERY = ServerEntity.FORCED_POS_UPDATE_PERIOD;

    /** There is something to do for the entity. */
    public static final int BUSY = 0;
    /** {@code sendChanges} is not called: nobody sees the entity, and its chunk does not tick entities. */
    static final int NOT_CALLED = 1;
    /** The call of {@code sendChanges} was counted, and it would not have looked at the entity. */
    static final int COUNTED = 2;
    /** The call was counted, and it would have compared the entity with what was sent. */
    static final int COMPARED = 3;

    private int weft$callsLeft = -1; // how many calls of sendChanges need not happen; -1: always do everything
    private int weft$untilCompare; // how many of them until the next one that compares the entity with what was sent
    private int weft$interval;
    private int weft$skipped;
    private int weft$skippedCompares;

    // what the entity looked like when a comparison had nothing to send
    private int weft$sentMoves;
    private float weft$yRot;
    private float weft$xRot;
    private float weft$headRot;
    private boolean weft$onGround;
    private boolean weft$trackDelta;
    private double weft$dx;
    private double weft$dy;
    private double weft$dz;

    protected IdleTracking(final Entity entity) {
        super(entity);
    }

    /**
     * Whether the tracker has nothing to do for this entity in this tick. If so, this tick counts as done.
     *
     * @param chunk the chunk whose players were looked at last
     * @return {@link #BUSY}, {@link #NOT_CALLED}, {@link #COUNTED} or {@link #COMPARED}
     */
    protected final int weft$skip(
        final Entity entity, final Set<ServerPlayerConnection> seenBy, final NearbyPlayers.TrackedChunk chunk, final ViewTracker view
    ) {
        if (seenBy != this.weft$viewers) { // a plugin may have put its own set there
            return BUSY;
        }
        if (this.weft$nobody) {
            final NearbyPlayers.TrackedChunk now = entity.moonrise$getChunkData().nearbyPlayers;
            return now == this.weft$emptyChunk && (now == null || this.weft$version == now.weft$version)
                && !entity.moonrise$getChunkStatus().isOrAfter(FullChunkStatus.ENTITY_TICKING) ? NOT_CALLED : BUSY;
        }
        if (this.weft$callsLeft < 0 || !this.weft$knows() || chunk == null) {
            return BUSY;
        }
        view.refresh();
        if (this.weft$isCheck(view) || entity.weft$dataDirty || entity.hasImpulse || entity.hurtMarked
            || entity.moonrise$getChunkData().nearbyPlayers != chunk) {
            return BUSY;
        }
        if (this.weft$range != null ? !ChunkAudience.SWITCH.on() || !this.weft$sameAudience(entity, chunk, view, view.different())
            : this.weft$epoch != view.epoch || !this.weft$sameViewers(entity, chunk, view)) {
            return BUSY;
        }
        if (!this.weft$seen && !entity.moonrise$getChunkStatus().isOrAfter(FullChunkStatus.ENTITY_TICKING)) {
            return NOT_CALLED;
        }
        if (this.weft$callsLeft == 0) {
            return BUSY;
        }
        int result = COUNTED;
        if (this.weft$untilCompare == 0) {
            if (!this.weft$looksAsSent(entity)) {
                return BUSY;
            }
            this.weft$untilCompare = this.weft$interval;
            ++this.weft$skippedCompares;
            result = COMPARED;
        }
        --this.weft$untilCompare;
        --this.weft$callsLeft;
        ++this.weft$skipped;
        return result;
    }

    /** Reads a field at each end of this object, and the viewers. */
    final int weft$touch() {
        return this.weft$callsLeft + (int) this.weft$epoch + (this.weft$seen ? 1 : 0) + this.weft$touchBits();
    }

    private boolean weft$looksAsSent(final Entity entity) {
        if (entity.weft$moves != this.weft$sentMoves || entity.getYRot() != this.weft$yRot || entity.getXRot() != this.weft$xRot
            || entity.onGround != this.weft$onGround || entity.getVehicle() != null) {
            return false;
        }
        if (this.weft$trackDelta) {
            final Vec3 delta = entity.getDeltaMovement();
            if (delta.x != this.weft$dx || delta.y != this.weft$dy || delta.z != this.weft$dz) {
                return false;
            }
        }
        return !(entity instanceof final LivingEntity living)
            || living.yHeadRot == this.weft$headRot && living.getAttributes().getAttributesToSync().isEmpty();
    }

    /** {@link ServerEntity#sendChanges} runs: tell it about the calls that did not happen. */
    public final void weft$catchUp(final ServerEntity sender) {
        this.weft$callsLeft = -1;
        if (this.weft$skipped != 0) {
            sender.weft$count(this.weft$skipped, this.weft$skippedCompares);
            this.weft$skipped = 0;
            this.weft$skippedCompares = 0;
        }
    }

    /** The tracker has done everything for this entity. Find out for how long that is enough. */
    public final void weft$rest(final Entity entity, final ServerEntity sender) {
        // Without them the viewers are looked at in every tick anyway. That includes all entities of a plugin's class.
        if (!this.weft$knows() || this.weft$skipped != 0 || entity instanceof ServerPlayer || sender.weft$tracker != this
            || entity instanceof ItemFrame frame && this.weft$seen && frame.getItem().getItem() instanceof MapItem) {
            return;
        }
        entity.weft$dataDirty = entity.getEntityData().isDirty();
        final int calls = sender.weft$calls();
        final int interval = sender.weft$interval();
        if (calls < 0 || interval <= 0) {
            return;
        }
        this.weft$interval = interval;
        final int past = calls % interval;
        this.weft$untilCompare = past == 0 ? 0 : interval - past;
        final int pastFull = calls % FULL_EVERY;
        this.weft$callsLeft = pastFull == 0 ? 0 : FULL_EVERY - pastFull;
        if (!sender.weft$isUpToDate(FULL_EVERY)) {
            this.weft$callsLeft = Math.min(this.weft$callsLeft, this.weft$untilCompare);
            return;
        }
        this.weft$sentMoves = entity.weft$moves;
        this.weft$yRot = entity.getYRot();
        this.weft$xRot = entity.getXRot();
        this.weft$headRot = entity.getYHeadRot();
        this.weft$onGround = entity.onGround;
        this.weft$trackDelta = sender.weft$sendsDelta();
        final Vec3 delta = entity.getDeltaMovement();
        this.weft$dx = delta.x;
        this.weft$dy = delta.y;
        this.weft$dz = delta.z;
    }

    // verify only
    protected final void weft$countBroadcast() {
        final Here here = Here.orNull();
        if (here != null) {
            ++here.broadcasts;
        }
    }

    /** Makes the call that was just skipped and looks at what it did, then puts the counters back. */
    protected final void weft$verifyIdle(final Entity entity, final ServerEntity sender, final int result) {
        if (result == NOT_CALLED) {
            Verify.check(
                "trackidle", this.weft$viewers.isEmpty() && !entity.moonrise$getChunkStatus().isOrAfter(FullChunkStatus.ENTITY_TICKING),
                () -> entity + " counts as not sent"
            );
            return;
        }
        final List<Object> before = sender.weft$state();
        final int calls = this.weft$skipped;
        final int compares = this.weft$skippedCompares;
        final int callsLeft = this.weft$callsLeft;
        --this.weft$skipped;
        this.weft$skippedCompares -= result == COMPARED ? 1 : 0;
        final Here here = Here.now();
        here.broadcasts = 0;
        sender.sendChanges();
        sender.weft$count(-calls, -compares);
        final List<Object> after = sender.weft$state();
        final int broadcasts = here.broadcasts;
        Verify.check(
            "trackidle", broadcasts == 0 && before.equals(after),
            () -> entity + " sent " + broadcasts + " packets, " + before + " became " + after
        );
        this.weft$skipped = calls;
        this.weft$skippedCompares = compares;
        this.weft$callsLeft = callsLeft;
    }
}
