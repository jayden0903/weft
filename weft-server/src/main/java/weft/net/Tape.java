package weft.net;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketType;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.network.protocol.game.GamePacketTypes;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.area.Here;
import weft.team.Team;

/**
 * What one thread sends to several players at once, written down one time each, in the order in which it is sent. Every
 * event loop reads all of it and gives each packet to those of its connections that are in the packet's audience. So the
 * thread that sends does the same work for one viewer and for a thousand.
 *
 * <p>Packets for a single player do not come here, they are tasks of the event loop as always. For a player to get
 * everything in the right order, the queue of the event loop notes how far the tape was when a task is added
 * ({@link LoopQueue}), and reads up to there before it runs the task. That holds for everyone who gives the event loop
 * something to do, plugins that write to a channel directly included.</p>
 *
 * <p>One writer. Each thread that runs areas has a tape of its own, see {@link weft.turn.Turn#tape}. What two of them send in the same tick has no order,
 * as the two areas have none. A thread that gives an event loop something to do makes it read first what it can know of: its own tape, and
 * the main thread all of them unless it is running an area itself.</p>
 */
public final class Tape {

    public static final Switch SWITCH = Switch.of("tape", true);

    /** The one of the main thread. */
    public static final Tape MAIN = new Tape(0);
    /** By {@link #index}. Never changed once written. */
    private static volatile Tape[] all = {MAIN};

    /** A piece of the tape. Filled from the start, what is there never changes. It goes away when all event loops are past it. */
    static final class Segment {

        static final int PACKETS = 512;
        static final int BYTES = 16 * 1024;

        final long first; // the position of the first packet
        final byte[] bytes = new byte[BYTES];
        final int[] ends = new int[PACKETS]; // where the bytes of a packet end, they begin where the ones before end
        final SharedPacket[] packets = new SharedPacket[PACKETS]; // instead of the bytes
        final Audience[] audiences = new Audience[PACKETS];
        final Roster[] rosters = new Roster[PACKETS];
        final int[][] numbers = Weft.VERIFY ? new int[PACKETS][] : null; // of the packet for each of the players
        volatile int size = -1; // set when there is a next one
        volatile Segment next;

        Segment(final long first) {
            this.first = first;
        }
    }

    private static final int LARGEST_MOVE = 80; // bytes

    private static final VarHandle HEAD;

    static {
        try {
            HEAD = MethodHandles.lookup().findVarHandle(Tape.class, "head", long.class);
        } catch (final ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    // the writing thread
    private Segment segment = new Segment(0L);
    private int size;
    private int end;
    private long written;
    private boolean ticking;
    private boolean news;
    private static int ticks;
    final int index;

    /** How many packets are there, for the other threads. */
    @SuppressWarnings("unused")
    private long head;

    private Tape(final int index) {
        this.index = index;
        this.ticking = index != 0; // the others only work during a tick
    }

    /** For a thread that is going to run areas. */
    public static Tape create() {
        synchronized (Tape.class) {
            final Tape tape = new Tape(all.length);
            final Tape[] tapes = Arrays.copyOf(all, all.length + 1);
            tapes[tape.index] = tape;
            TapeReader.open(tape);
            all = tapes;
            return tape;
        }
    }

    static Tape[] all() {
        return all;
    }

    /** The one that the calling thread writes to. Null if it is not a thread that ticks. */
    @Nullable
    public static Tape here() {
        final Here here = Here.orNull();
        if (here == null || !here.isTicking()) {
            return null;
        }
        final Tape tape = here.turn.tape;
        return tape == null ? MAIN : tape;
    }

    /** Server thread, before areas run: what it has sent comes before everything that they send. */
    public static void handOver() {
        for (final TapeReader reader : NetLoops.readers()) {
            reader.queue.noteAll();
        }
    }

    long head() {
        weft.compat.protocollib.Round.interrupt(); // Weft - heavy: what is on its way there comes first
        return (long) HEAD.getAcquire(this);
    }

    Segment start() {
        return this.segment;
    }

    // ---- the format that all connections of the server share

    private static volatile boolean known;
    private static boolean usable;
    private static boolean compressed; // small packets get another byte that says that they are not
    private static final int[] IDS = new int[6];
    public static final int POS = 0;
    public static final int ROT = 1;
    public static final int POS_ROT = 2;
    public static final int HEAD_ROT = 3;
    public static final int MOTION = 4;
    public static final int SYNC = 5;
    private static final PacketType<?>[] TYPES = {
        GamePacketTypes.CLIENTBOUND_MOVE_ENTITY_POS, GamePacketTypes.CLIENTBOUND_MOVE_ENTITY_ROT, GamePacketTypes.CLIENTBOUND_MOVE_ENTITY_POS_ROT,
        GamePacketTypes.CLIENTBOUND_ROTATE_HEAD, GamePacketTypes.CLIENTBOUND_SET_ENTITY_MOTION, GamePacketTypes.CLIENTBOUND_ENTITY_POSITION_SYNC
    };

    private static synchronized void findFormat() {
        final int threshold = MinecraftServer.getServer().getCompressionThreshold();
        compressed = threshold >= 0;
        usable = threshold < 0 || threshold > LARGEST_MOVE;
        Arrays.fill(IDS, -1);
        GameProtocols.CLIENTBOUND_TEMPLATE.listPackets((type, id) -> {
            for (int i = 0; i < TYPES.length; ++i) {
                if (TYPES[i] == type) {
                    IDS[i] = id;
                }
            }
        });
        for (final int id : IDS) {
            usable &= id >= 0;
        }
        known = true;
    }

    static boolean isUsualFormat(final int threshold) {
        return threshold < 0 ? !compressed : compressed && threshold > LARGEST_MOVE;
    }

    /** Of the packets that are written as bytes, all are shorter than 128. */
    static int headerLength() {
        return compressed ? 2 : 1;
    }

    // ---- writing

    /** A tick begins. What is written from now on is flushed at its end. */
    public void beginTick() {
        this.ticking = true;
    }

    /** Whether a packet for some players of the level may be written now. */
    public boolean isOpen() { // Weft - heavy: public
        return SWITCH.on() && NetLoops.hasReaders() && (this != MAIN || Team.isRunning() || MinecraftServer.getServer().isSameThread())
            && (this.ticking || News.SWITCH.on() && !PacketUtils.packetProcessing.isEmpty());
    }

    /**
     * Sends a packet to some players of one level. Everybody gets it as with {@code connection.send}.
     *
     * @return false if the caller has to do it
     */
    public boolean broadcast(final PlayerNumbers numbers, final Packet<?> packet, @Nullable final Audience audience) {
        return this.broadcast(numbers, packet, audience, false);
    }

    /** @param ownObjects whether the server makes a packet for every player, all with the same content */
    public boolean broadcast(final PlayerNumbers numbers, final Packet<?> packet, @Nullable final Audience audience, final boolean ownObjects) {
        if (audience == null || !this.isOpen() || !SharedPacket.isPlain(packet)) {
            return false;
        }
        final Roster roster = numbers.roster();
        if (audience.words() > roster.players.length >> 6) {
            return false;
        }
        Audience left = audience;
        if (!this.ticking) {
            // What a player gets as an answer to his own packet is not news.
            final PacketListener sender = PacketUtils.packetProcessing.peekFirst();
            if (sender instanceof final ServerGamePacketListenerImpl listener) {
                final int number = numbers.number(listener.player);
                if (number >= 0 && audience.contains(number) && roster.players[number] == listener) {
                    left = without(audience, number);
                    listener.send(packet);
                }
            }
        }
        if (roster.direct.any(left)) {
            left = sendDirect(roster, packet, left);
        }
        if (roster.injections != null && !left.isEmpty()) { // Weft - heavy
            left = roster.injections.pass(this, roster, packet, left, this.ticking);
        }
        if (left.isEmpty()) {
            return true;
        }
        if (!this.ticking) {
            this.news = true;
            News.addTape();
        }
        if (Team.isRunning()) { // its members write to one tape
            synchronized (this) {
                this.write(roster, new SharedPacket(packet, ownObjects), left);
            }
        } else {
            this.write(roster, new SharedPacket(packet, ownObjects), left);
        }
        return true;
    }

    private void write(final Roster roster, final SharedPacket packet, final Audience audience) {
        final int index = this.next(0);
        this.segment.packets[index] = packet;
        this.finish(index, audience, roster);
    }

    /** The same for these players, who are all in one level. */
    public boolean broadcast(final List<ServerPlayer> players, final Packet<?> packet) {
        if (!this.isOpen()) {
            return false;
        }
        final PlayerNumbers numbers = players.get(0).serverLevel().getChunkSource().chunkMap.weft$numbers;
        return this.broadcast(numbers, packet, numbers.audience(players));
    }

    /** The same for those of these players to whom {@code PlayerList.broadcast} sends it. */
    public boolean broadcast(final ServerLevel level, final ServerPlayer[] players, @Nullable final Player except, final Packet<?> packet) {
        if (!this.isOpen() || !SharedPacket.isPlain(packet)) {
            return false;
        }
        final PlayerNumbers numbers = level.getChunkSource().chunkMap.weft$numbers;
        final ServerPlayerConnection[] connections = numbers.connections();
        final long[] bits = new long[connections.length >> 6];
        for (final ServerPlayer player : players) {
            if (player != except && (except == null || player.weft$canSee(except)) && !numbers.add(player, connections, bits)) {
                return false;
            }
        }
        return this.broadcast(numbers, packet, Audience.of(bits));
    }

    /** The same for everybody near a place, with the conditions of {@code PlayerList.broadcast}. */
    public boolean broadcast(final List<ServerPlayer> players, @Nullable final Player except, final double x, final double y, final double z, final double radius, final ResourceKey<Level> dimension, final Packet<?> packet) {
        if (!this.isOpen() || !SharedPacket.isPlain(packet)) {
            return false;
        }
        final ServerLevel level = MinecraftServer.getServer().getLevel(dimension);
        if (level == null) {
            return false;
        }
        final PlayerNumbers numbers = level.getChunkSource().chunkMap.weft$numbers;
        final ServerPlayerConnection[] connections = numbers.connections();
        final long[] bits = new long[connections.length >> 6];
        for (int i = 0, size = players.size(); i < size; ++i) {
            final ServerPlayer player = players.get(i);
            if (player == except || player.level().dimension() != dimension) {
                continue;
            }
            final double dx = x - player.getX();
            final double dy = y - player.getY();
            final double dz = z - player.getZ();
            if (dx * dx + dy * dy + dz * dz < radius * radius && (except == null || player.getBukkitEntity().canSee(except.getBukkitEntity()))
                && !numbers.add(player, connections, bits)) {
                return false;
            }
        }
        return this.broadcast(numbers, packet, Audience.of(bits));
    }

    private static Audience without(final Audience audience, final int number) {
        final long[] bits = new long[audience.words()];
        for (int i = 0; i < bits.length; ++i) {
            bits[i] = audience.word(i);
        }
        bits[number >> 6] &= ~(1L << number);
        return Audience.of(bits);
    }

    /** @return the others */
    private static Audience sendDirect(final Roster roster, final Packet<?> packet, final Audience audience) {
        final long[] bits = new long[audience.words()];
        for (int i = 0; i < bits.length; ++i) {
            final long word = audience.word(i);
            long direct = word & roster.direct.word(i);
            bits[i] = word & ~direct;
            for (; direct != 0L; direct &= direct - 1L) {
                roster.players[(i << 6) + Long.numberOfTrailingZeros(direct)].send(packet);
            }
        }
        return Audience.of(bits);
    }

    /** The place for a packet that is written as bytes, or -1 if one of its viewers needs the object. */
    private int beginMove(final Roster roster, final Audience audience) {
        if (!known) {
            findFormat();
        }
        if (!usable || audience.words() > roster.players.length >> 6 || roster.direct.any(audience) || roster.wantsPackets.any(audience)) {
            return -1;
        }
        return this.next(LARGEST_MOVE);
    }

    /**
     * The packets that make up most of a crowd, without an object for each of them.
     *
     * @param kind one of the constants above, the parameters after the next one depend on it
     * @return false if the caller has to make the packet and send it
     */
    public boolean move(final PlayerNumbers numbers, final Audience audience, final int kind, final int id, final int x, final int y, final int z, final byte yRot, final byte xRot, final boolean onGround) {
        if (!this.ticking || Team.isRunning() || !this.isOpen()) {
            return false;
        }
        final Roster roster = numbers.roster();
        if (roster.injections != null && !roster.injections.ignores(kind)) { // Weft - heavy
            return false;
        }
        final int index = this.beginMove(roster, audience);
        if (index < 0) {
            return false;
        }
        this.writeMove(index, roster, audience, kind, id, x, y, z, yRot, xRot, onGround);
        return true;
    }

    private void writeMove(final int index, final Roster roster, final Audience audience, final int kind, final int id, final int x, final int y, final int z, final byte yRot, final byte xRot, final boolean onGround) {
        final byte[] bytes = this.segment.bytes;
        final int start = this.end;
        int at = this.header(bytes, start, kind, id);
        if (kind == POS || kind == POS_ROT || kind == MOTION) {
            at = writeShort(bytes, at, x);
            at = writeShort(bytes, at, y);
            at = writeShort(bytes, at, z);
        }
        if (kind == ROT || kind == POS_ROT || kind == HEAD_ROT) {
            bytes[at++] = yRot;
        }
        if (kind == ROT || kind == POS_ROT) {
            bytes[at++] = xRot;
        }
        if (kind == POS || kind == ROT || kind == POS_ROT) {
            bytes[at++] = (byte) (onGround ? 1 : 0);
        }
        this.finishMove(index, bytes, start, at, audience, roster);
    }

    // Weft start - heavy
    /** Whether {@link #writeSeen} works with the format of this server. */
    public boolean knowsFormat() {
        if (!known) {
            findFormat();
        }
        return usable;
    }

    /**
     * Writes a packet that the listeners of a plugin have seen for each of these players. For them it is on its way since then:
     * whatever has happened to a connection in the meantime comes after it.
     */
    public void writeSeen(final Roster roster, final Audience audience, final weft.compat.protocollib.Move move) {
        final int index = this.next(LARGEST_MOVE);
        if (move.kind == SYNC) {
            this.writeSync(index, roster, audience, move.id, move.position, move.delta, move.yRotExact, move.xRotExact, move.onGround);
        } else {
            this.writeMove(index, roster, audience, move.kind, move.id, move.x, move.y, move.z, move.yRot, move.xRot, move.onGround);
        }
    }
    // Weft end - heavy

    public boolean sync(final PlayerNumbers numbers, final Audience audience, final int id, final Vec3 position, final Vec3 delta, final float yRot, final float xRot, final boolean onGround) {
        if (!this.ticking || Team.isRunning() || !this.isOpen()) {
            return false;
        }
        final Roster roster = numbers.roster();
        if (roster.injections != null && !roster.injections.ignores(SYNC)) { // Weft - heavy
            return false;
        }
        final int index = this.beginMove(roster, audience);
        if (index < 0) {
            return false;
        }
        this.writeSync(index, roster, audience, id, position, delta, yRot, xRot, onGround);
        return true;
    }

    private void writeSync(final int index, final Roster roster, final Audience audience, final int id, final Vec3 position, final Vec3 delta, final float yRot, final float xRot, final boolean onGround) {
        final byte[] bytes = this.segment.bytes;
        final int start = this.end;
        int at = this.header(bytes, start, SYNC, id);
        at = writeDouble(bytes, at, position.x);
        at = writeDouble(bytes, at, position.y);
        at = writeDouble(bytes, at, position.z);
        at = writeDouble(bytes, at, delta.x);
        at = writeDouble(bytes, at, delta.y);
        at = writeDouble(bytes, at, delta.z);
        at = writeInt(bytes, at, Float.floatToIntBits(yRot));
        at = writeInt(bytes, at, Float.floatToIntBits(xRot));
        bytes[at++] = (byte) (onGround ? 1 : 0);
        this.finishMove(index, bytes, start, at, audience, roster);
    }

    private int header(final byte[] bytes, final int start, final int kind, final int id) {
        int at = start + 1;
        if (compressed) {
            bytes[at++] = 0;
        }
        at = writeVarInt(bytes, at, IDS[kind]);
        return writeVarInt(bytes, at, id);
    }

    private void finishMove(final int index, final byte[] bytes, final int start, final int end, final Audience audience, final Roster roster) {
        bytes[start] = (byte) (end - start - 1);
        this.end = end;
        this.finish(index, audience, roster);
    }

    private static int writeVarInt(final byte[] bytes, int at, int value) {
        while ((value & ~0x7F) != 0) {
            bytes[at++] = (byte) (value | 0x80);
            value >>>= 7;
        }
        bytes[at++] = (byte) value;
        return at;
    }

    private static int writeShort(final byte[] bytes, final int at, final int value) {
        bytes[at] = (byte) (value >> 8);
        bytes[at + 1] = (byte) value;
        return at + 2;
    }

    private static int writeInt(final byte[] bytes, final int at, final int value) {
        INT.set(bytes, at, value);
        return at + 4;
    }

    private static int writeDouble(final byte[] bytes, final int at, final double value) {
        LONG.set(bytes, at, Double.doubleToLongBits(value));
        return at + 8;
    }

    private static final VarHandle INT = MethodHandles.byteArrayViewVarHandle(int[].class, java.nio.ByteOrder.BIG_ENDIAN);
    private static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, java.nio.ByteOrder.BIG_ENDIAN);

    /** The place for the next packet, with room for so many bytes. */
    private int next(final int bytes) {
        weft.compat.protocollib.Round.interrupt(); // Weft - heavy: the same as in head()
        if (this.size == Segment.PACKETS || this.end + bytes > Segment.BYTES) {
            this.turn();
        }
        return this.size;
    }

    private void turn() {
        final Segment next = new Segment(this.written);
        this.segment.next = next;
        this.segment.size = this.size;
        this.segment = next;
        this.size = 0;
        this.end = 0;
    }

    private void finish(final int index, final Audience audience, final Roster roster) {
        final Segment segment = this.segment;
        segment.ends[index] = this.end;
        segment.audiences[index] = audience;
        segment.rosters[index] = roster;
        if (Weft.VERIFY) {
            this.verify(segment, index, audience, roster);
        }
        ++this.size;
        HEAD.setRelease(this, ++this.written);
    }

    // ---- handing over

    /**
     * At the end of a tick, by the server thread, when no area runs: every event loop reads the rest of all tapes and flushes. The areas leave that to it: then the network
     * threads have most of their work between the ticks, when nobody waits for a core.
     */
    public static void endTick() {
        MAIN.ticking = false;
        if (!SWITCH.on()) {
            MAIN.flushNews();
            return;
        }
        MAIN.news = false;
        final boolean clean = (++ticks & 63) == 0;
        if (clean) { // nobody holds on to what was sent long ago
            for (final Tape tape : Tape.all) {
                if (tape.size != 0) {
                    tape.turn();
                }
            }
            for (final ServerLevel level : MinecraftServer.getServer().getAllLevels()) {
                level.getChunkSource().chunkMap.weft$numbers.forgetRoster();
            }
        }
        for (final TapeReader reader : NetLoops.readers()) {
            if (clean) { // those without players too
                reader.loop.execute(reader.clean);
            } else if (reader.mayHaveConnections()) {
                reader.loop.execute(reader.flushAll);
            }
        }
    }

    /** Between two ticks: flushes what was written since. */
    void flushNews() {
        if (this.news) {
            this.news = false;
            for (final TapeReader reader : NetLoops.readers()) {
                if (reader.mayHaveConnections()) {
                    reader.loop.execute(reader.flushDirty);
                }
            }
        }
    }

    /** At the end of a tick, for one player: whether {@link #endTick} flushes his packets. */
    public static boolean flushes(final Connection connection) {
        final TapeConnection found = connection.weft$tape;
        return SWITCH.on() && found != null && found.seen == connection.channel;
    }

    // ---- reading, for the few who need more than the bytes

    static Packet<?> decode(final Connection connection, final Segment segment, final int from, final int to) {
        final int start = from + headerLength();
        return (Packet<?>) connection.weft$playProtocol.codec().decode(Unpooled.wrappedBuffer(segment.bytes, start, to - start));
    }

    private void verify(final Segment segment, final int index, final Audience audience, final Roster roster) {
        final int[] numbers = new int[audience.size()];
        int count = 0;
        Connection any = null;
        for (int i = 0; i < audience.words(); ++i) {
            for (long bits = audience.word(i); bits != 0L; bits &= bits - 1L) {
                any = roster.connections[(i << 6) + Long.numberOfTrailingZeros(bits)].connection;
                numbers[count++] = Here.owns(any.getPlayer()) && !Team.isRunning() ? any.weft$lazySend.number() : 0; // the packets of others have no number
            }
        }
        segment.numbers[index] = numbers;
        final int from = index == 0 ? 0 : segment.ends[index - 1];
        final int to = segment.ends[index];
        if (from == to) {
            return;
        }
        // Paper's codec has to read it and to write the same bytes again.
        final Packet<?> packet = decode(any, segment, from, to);
        final ByteBuf buffer = Unpooled.buffer();
        @SuppressWarnings("unchecked") final net.minecraft.network.codec.StreamCodec<ByteBuf, Packet<?>> codec
            = (net.minecraft.network.codec.StreamCodec<ByteBuf, Packet<?>>) (Object) any.weft$playProtocol.codec();
        codec.encode(buffer, packet);
        final ByteBuf frame = Unpooled.buffer();
        VarInt.write(frame, buffer.readableBytes() + (compressed ? 1 : 0));
        if (compressed) {
            frame.writeByte(0);
        }
        frame.writeBytes(buffer);
        Verify.check("tape.bytes", frame.equals(Unpooled.wrappedBuffer(segment.bytes, from, to - from)), () -> packet.type().toString());
    }

    /** Verify mode: that these bytes are what Paper would have sent. */
    public void verifyLast(final Packet<?> expected, final Set<ServerPlayerConnection> viewers) {
        if (viewers.isEmpty()) {
            return;
        }
        final Connection connection = ((ServerGamePacketListenerImpl) viewers.iterator().next()).connection;
        final int index = this.size - 1;
        if (this.segment.rosters[index].injections != null) this.segment.rosters[index].injections.verifyNobody(expected, this.segment.audiences[index]); // Weft - heavy
        final int from = index == 0 ? 0 : this.segment.ends[index - 1];
        final int start = from + headerLength();
        final ByteBuf buffer = Unpooled.buffer();
        @SuppressWarnings("unchecked") final net.minecraft.network.codec.StreamCodec<ByteBuf, Packet<?>> codec
            = (net.minecraft.network.codec.StreamCodec<ByteBuf, Packet<?>>) (Object) connection.weft$playProtocol.codec();
        codec.encode(buffer, expected);
        Verify.check("tape.moves", buffer.equals(Unpooled.wrappedBuffer(this.segment.bytes, start, this.segment.ends[index] - start)), () -> expected.type().toString());
    }

}
