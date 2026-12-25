package weft.net;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import weft.Weft;
import weft.area.Here;

/**
 * What one thread sends while several threads run pieces of a loop that Paper runs on one. Nothing of it leaves the server until all are done: then the main thread takes the
 * pieces in the order of the loop and sends what is in them, see {@link TapeStrips}. So every player gets the same packets in the same order as from Paper's loop, and only
 * one thread ever writes to the {@link Tape} and to the queues of the event loops.
 *
 * <p>Everything ends up here: what goes to several players through {@link Tape#MAIN}, and what goes to one through {@link Connection#send}. Whoever sends need not know
 * about it. A listener that runs on the main thread for the turn of another thread ({@link weft.lane.Lane}) writes to the strip of that turn.</p>
 */
public final class TapeStrip {

    /** How many loops of several threads there are. Written by the main thread before the others begin, and when they are done. */
    static int open;
    /** Players wait for chunks that were put down for them, see {@link ChunkSends#before}. Written by the main thread. */
    static boolean waits;

    /** What is not for the tape. The main thread does it when its turn has come. */
    private interface Step extends Runnable {
    }

    private record Single(Connection receiver, Packet<?> packet, @Nullable PacketSendListener listener, boolean flush) implements Step {
        @Override
        public void run() {
            this.receiver.send(this.packet, this.listener, this.flush);
        }
    }

    private record Task(Runnable task) implements Step {
        @Override
        public void run() {
            this.task.run();
        }
    }

    /** A packet that listeners of ProtocolLib want to see. They run on the server thread, once for all players where that is known to be enough. */
    private record Seen(Roster roster, PlayerNumbers numbers, Packet<?> packet, Audience audience, boolean ownObjects, @Nullable Entity about) implements Step {
        @Override
        public void run() {
            if (this.numbers.connections() == this.roster.players && Tape.MAIN.broadcast(this.numbers, this.packet, this.audience, this.ownObjects, this.about)) {
                return;
            }
            for (int i = 0; i < this.audience.words(); ++i) { // a listener has thrown somebody out: the numbers are those of before
                for (long word = this.audience.word(i); word != 0L; word &= word - 1L) {
                    this.roster.players[(i << 6) + Long.numberOfTrailingZeros(word)].send(this.packet);
                }
            }
        }
    }

    /**
     * An entity that the tracker shows to players in advance. Before it is its turn a listener on the server thread can hide it from one of them, remove it or take it to another level, and
     * the client hears of that at once. Whoever does not see it any more must not get this afterwards, he would keep it for ever.
     */
    private record Shown(ChunkMap.TrackedEntity tracker, Entity entity, PlayerNumbers numbers, List<ServerPlayer> viewers, Packet<?> packet) implements Step {
        @Override
        public void run() {
            this.decided().run();
        }

        /** Main thread, while nobody else writes what it reads. */
        Told decided() {
            final List<ServerPlayer> left = new ArrayList<>(this.viewers.size());
            if (this.entity.moonrise$getTrackedEntity() != this.tracker) {
                return new Told(this.entity, this.numbers, left, null, this.packet);
            }
            for (final ServerPlayer player : this.viewers) {
                if (this.tracker.seenBy.contains(player.connection)) {
                    left.add(player);
                }
            }
            return new Told(this.entity, this.numbers, left, left.size() > 1 ? this.numbers.audience(left) : null, this.packet);
        }
    }

    /** The same after it was found out who sees it: nothing of the server is looked at any more. */
    private record Told(Entity entity, PlayerNumbers numbers, List<ServerPlayer> viewers, @Nullable Audience audience, Packet<?> packet) implements Step {
        @Override
        public void run() {
            if (this.audience != null && Tape.MAIN.broadcast(this.numbers, this.packet, this.audience, true, this.entity)) {
                return;
            }
            final SharedPacket shared = this.viewers.size() > 1 ? new SharedPacket(this.packet, true) : null; // a plugin may write into the object of one of them
            for (final ServerPlayer player : this.viewers) {
                player.connection.send(shared == null ? this.packet : shared.object(player.connection.connection));
            }
        }
    }

    final int slot;
    /** The piece that is being run, or -1: then nothing may be written here. */
    private int place = -1;
    private int from;

    PlayerNumbers numbers;
    Roster roster;
    byte[] bytes = new byte[4096];
    int[] ends = new int[256]; // as in Tape.Segment
    /** A {@link SharedPacket}, null for one that is there as bytes, or a {@link Step}. */
    Object[] packets = new Object[256];
    Audience[] audiences = new Audience[256];
    int size;
    private int end;
    /** One of them is not only a packet: it looks at the server when its turn has come. */
    boolean looks;
    /** There is a {@link Shown} in it. */
    private boolean shows;

    TapeStrip(final int slot) {
        this.slot = slot;
    }

    /** Whether several threads may be sending. */
    public static boolean isOpen() {
        return open != 0;
    }

    /** Whether {@link #take(Connection, Packet, PacketSendListener, boolean)} has to be asked. */
    public static boolean isAsked() {
        return open != 0 || waits;
    }

    /** The one of the calling thread, or null if what it sends can go out at once. */
    @Nullable
    static TapeStrip now() {
        final TapeStrip strip = own();
        if (strip == null && waits) {
            ChunkSends.beforeTape();
        }
        return strip;
    }

    @Nullable
    private static TapeStrip own() {
        if (open == 0) {
            return null;
        }
        final Here here = Here.orNull();
        final TapeStrip strip = here == null ? null : here.turn.strip;
        return strip == null || strip.place < 0 ? null : strip;
    }

    /** From {@link Connection#send}. False if it has to be sent now. */
    public static boolean take(final Connection receiver, final Packet<?> packet, @Nullable final PacketSendListener listener, final boolean flush) {
        final TapeStrip strip = own();
        if (strip == null) {
            if (waits) {
                ChunkSends.before(receiver);
            }
            return false;
        }
        strip.add(new Single(receiver, packet, listener, flush));
        return true;
    }

    /** Something that must stay behind the packets that were sent before. False if it has to be done now. */
    public static boolean take(final Runnable task) {
        final TapeStrip strip = now();
        if (strip == null) {
            return false;
        }
        strip.looks = true;
        strip.add(new Task(task));
        return true;
    }

    /** From the tracker: these players begin to see the entity. False if they have to be told now. */
    public static boolean show(final IdleTracking tracker, final Entity entity, final PlayerNumbers numbers, final List<ServerPlayer> viewers, final Packet<?> packet) {
        final TapeStrip strip = TrackerPass.eye() == null ? null : now();
        if (strip == null) {
            return false;
        }
        strip.shows = true;
        strip.add(new Shown((ChunkMap.TrackedEntity)tracker, entity, numbers, viewers, packet));
        return true;
    }

    // ---- the thread that owns it

    /** The piece at this place of the loop begins. */
    void begin(final int place) {
        this.place = place;
        this.from = this.size;
    }

    /** @return where what it has sent is, or 0 if that is nothing */
    long end() {
        this.place = -1;
        return this.from == this.size ? 0L : (long)(this.slot + 1) << 48 | (long)this.from << 24 | this.size;
    }

    private void add(final Object packet) {
        final int index = this.next(0);
        this.packets[index] = packet;
        this.finish(index, null);
    }

    private int next(final int bytes) {
        if (this.size == this.ends.length) {
            final int more = this.size * 2;
            this.ends = Arrays.copyOf(this.ends, more);
            this.packets = Arrays.copyOf(this.packets, more);
            this.audiences = Arrays.copyOf(this.audiences, more);
        }
        if (this.end + bytes > this.bytes.length) {
            this.bytes = Arrays.copyOf(this.bytes, this.bytes.length * 2);
        }
        return this.size;
    }

    private void finish(final int index, @Nullable final Audience audience) {
        this.ends[index] = this.end;
        this.audiences[index] = audience;
        ++this.size;
    }

    /** Somebody may have come or gone in the turn of another thread since the pass began. Then everybody gets his packets one by one. */
    boolean knows(final PlayerNumbers numbers) {
        return numbers == this.numbers && numbers.connections() == this.roster.players;
    }

    // the same as in Tape

    boolean broadcast(final PlayerNumbers numbers, final Packet<?> packet, final Audience audience, final boolean ownObjects, @Nullable final Entity about) {
        if (!this.knows(numbers) || !SharedPacket.isPlain(packet)) {
            return false;
        }
        if (this.roster.injections != null && !this.roster.injections.ignores(packet, about, audience)) {
            this.looks = true;
            this.add(new Seen(this.roster, numbers, packet, audience, ownObjects, about));
            return true;
        }
        final SharedPacket shared = new SharedPacket(packet, ownObjects);
        Audience left = audience;
        if (this.roster.direct.any(left)) {
            left = Tape.sendDirect(this.roster, shared, left);
        }
        if (!left.isEmpty()) {
            final int index = this.next(0);
            this.packets[index] = shared;
            this.finish(index, left);
        }
        return true;
    }

    boolean move(final PlayerNumbers numbers, final Audience audience, final int kind, final int id, final int x, final int y, final int z, final byte yRot, final byte xRot, final boolean onGround) {
        if (!this.takesBytes(numbers, audience) || this.roster.injections != null && !this.roster.injections.ignores(kind, id, audience)) {
            return false;
        }
        final int index = this.next(Tape.LARGEST_MOVE);
        this.end = Tape.putMove(this.bytes, this.end, kind, id, x, y, z, yRot, xRot, onGround);
        this.finish(index, audience);
        return true;
    }

    boolean sync(final PlayerNumbers numbers, final Audience audience, final int id, final Vec3 position, final Vec3 delta, final float yRot, final float xRot, final boolean onGround) {
        if (!this.takesBytes(numbers, audience) || this.roster.injections != null && !this.roster.injections.ignores(Tape.SYNC, id, audience)) {
            return false;
        }
        final int index = this.next(Tape.LARGEST_MOVE);
        this.end = Tape.putSync(this.bytes, this.end, id, position, delta, yRot, xRot, onGround);
        this.finish(index, audience);
        return true;
    }

    private boolean takesBytes(final PlayerNumbers numbers, final Audience audience) {
        return this.knows(numbers) && Tape.takesBytes(this.roster, audience);
    }

    /** See {@link Tape#verifyLast}. */
    void verifyLast(final Packet<?> expected, final Set<ServerPlayerConnection> viewers) {
        if (!viewers.isEmpty()) {
            final int index = this.size - 1;
            Tape.verifyBytes(((ServerGamePacketListenerImpl)viewers.iterator().next()).connection, this.bytes, index == 0 ? 0 : this.ends[index - 1], this.ends[index], expected);
        }
    }

    // ---- the main thread, when all are done

    /** Sends this piece. */
    void send(final Tape tape, final int from, final int to) {
        for (int i = from; i < to; ) {
            if (this.packets[i] instanceof final Step step) {
                this.packets[i++] = null;
                if (Weft.TIMINGS) { // counted only: a look at the clock for each packet takes longer than the packet, and the more threads have written them the longer
                    TapeStrips.step(step instanceof final Single single ? single.packet : null);
                }
                step.run();
                continue;
            }
            int next = i + 1;
            while (next < to && !(this.packets[next] instanceof Step)) {
                ++next;
            }
            tape.append(this, i, next);
            TapeStrips.appended += next - i;
            i = next;
        }
    }

    /** Main thread, when all are done: from now on nothing in it looks at the server when it is sent. */
    void decide() {
        if (this.shows) {
            this.shows = false;
            for (int i = 0; i < this.size; ++i) {
                if (this.packets[i] instanceof final Shown shown) {
                    this.packets[i] = shown.decided();
                }
            }
        }
    }

    /** Afterwards nothing here refers to a packet or a player. */
    void clear() {
        Arrays.fill(this.packets, 0, this.size, null);
        Arrays.fill(this.audiences, 0, this.size, null);
        this.size = 0;
        this.end = 0;
        this.looks = this.shows = false;
        this.numbers = null;
        this.roster = null;
        this.place = -1;
        if (!Weft.VERIFY && this.bytes.length > 1 << 20) { // after something unusual
            this.bytes = new byte[4096];
        }
    }
}
