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
 *
 * <p>While several threads run a loop of one area together each writes to a {@link TapeStrip} of its own, and the main thread puts them together.</p>
 */
public final class Tape {

    public static final Switch SWITCH = Switch.of("tape", true);
    /** Packets of which the server makes one for each player, all with the same content. */
    private static final Switch OWN = Switch.of("tape.digging", true);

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

    static final int LARGEST_MOVE = 80; // bytes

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
    /** A tick is on, and what is written is flushed at its end. Changed by the server thread while no area runs. */
    private static boolean ticking;
    private boolean news;
    private boolean soon; // some of them, see News#isScenery
    private static int ticks;
    final int index;

    /** How many packets are there, for the other threads. */
    @SuppressWarnings("unused")
    private long head;

    private Tape(final int index) {
        this.index = index;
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

    /**
     * Server thread, before areas run: what it has sent comes before everything that they send. And when they are done, before it sends anything itself: a tape is only read
     * up to where somebody has noted it, and the one of this thread is noted first.
     */
    public static void handOver() {
        for (final TapeReader reader : NetLoops.readers()) {
            reader.queue.noteAll();
        }
    }

    /**
     * Any thread that ticks, before it goes on for players for whom another one has run a part of this tick: what that one has written comes before what this one sends. An event loop is told of
     * its own tape only by a thread that runs an area.
     */
    public static void handOver(final Tape tape) {
        for (final TapeReader reader : NetLoops.readers()) {
            if (reader.mayHaveConnections()) {
                reader.queue.note(tape);
            }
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
    public static void beginTick() {
        ticking = true;
    }

    /** Whether a packet for some players of the level may be written now. */
    public boolean isOpen() { // Weft - heavy: public
        return SWITCH.on() && NetLoops.hasReaders() && (this != MAIN || Team.isRunning() || MinecraftServer.getServer().isSameThread())
            && (ticking || News.SWITCH.on() && PacketUtils.weft$sender() != null);
    }

    /** Whether everything that is written now is flushed at the end of the tick. */
    boolean isTicking() {
        return ticking && this.isOpen();
    }

    /** Before several threads send: the players of a level for all of them. */
    static Roster prepare(final PlayerNumbers numbers) {
        if (!known) {
            findFormat();
        }
        return numbers.roster();
    }
    /**
     * Sends a packet to some players of one level. Everybody gets it as with {@code connection.send}.
     *
     * @return false if the caller has to do it
     */
    public boolean broadcast(final PlayerNumbers numbers, final Packet<?> packet, @Nullable final Audience audience) {
        return this.broadcast(numbers, packet, audience, false);
    }

    // Weft start - quiet
    /** @param about the entity that the packet is about */
    public boolean broadcast(final PlayerNumbers numbers, final Packet<?> packet, @Nullable final Audience audience, final net.minecraft.world.entity.Entity about) {
        return this.broadcast(numbers, packet, audience, false, about);
    }

    /** @param ownObjects whether the server makes a packet for every player, all with the same content */
    public boolean broadcast(final PlayerNumbers numbers, final Packet<?> packet, @Nullable final Audience audience, final boolean ownObjects) {
        return this.broadcast(numbers, packet, audience, ownObjects, null);
    }

    public boolean broadcast(final PlayerNumbers numbers, final Packet<?> packet, @Nullable final Audience audience, final boolean ownObjects, @Nullable final net.minecraft.world.entity.Entity about) {
    // Weft end - quiet
        if (audience == null) {
            return false;
        }
        final TapeStrip strip = TapeStrip.now();
        if (strip != null) {
            return strip.broadcast(numbers, packet, audience, ownObjects, about);
        }
        return this.isOpen() && SharedPacket.isPlain(packet) && this.broadcast(numbers, new SharedPacket(packet, ownObjects, !ticking), audience, about);
    }

    private boolean broadcast(final PlayerNumbers numbers, final SharedPacket shared, final Audience audience, @Nullable final net.minecraft.world.entity.Entity about) {
        final Packet<?> packet = shared.packet;
        final Roster roster = numbers.roster();
        if (audience.words() > roster.players.length >> 6) {
            return false;
        }
        Audience left = audience;
        if (!ticking) {
            // What a player gets as an answer to his own packet is not news.
            final PacketListener sender = PacketUtils.weft$sender();
            if (sender instanceof final ServerGamePacketListenerImpl listener) {
                final int number = numbers.number(listener.player);
                if (number >= 0 && audience.contains(number) && roster.players[number] == listener) {
                    left = without(audience, number);
                    final TapeConnection own = roster.connections[number];
                    if (own == null || !own.answer(listener, shared, roster.injections != null && roster.injections.isQuiet(packet, about))) {
                        listener.send(shared.object(listener.connection));
                    }
                }
            }
        }
        if (roster.direct.any(left)) {
            left = sendDirect(roster, shared, left);
        }
        if (roster.injections != null && !left.isEmpty()) { // Weft - heavy
            left = roster.injections.pass(this, roster, packet, left, ticking, about); // Weft - quiet
        }
        if (left.isEmpty()) {
            return true;
        }
        if (!ticking) {
            final boolean soon = !News.isScenery(packet);
            this.news = true;
            this.soon |= soon;
            if (this == MAIN) {
                News.addTape(soon);
            }
        }
        if (Team.isRunning()) { // its members write to one tape
            synchronized (this) {
                this.write(roster, shared, left);
            }
        } else {
            this.write(roster, shared, left);
        }
        return true;
    }

    private static final Switch ITSELF = Switch.of("tape.itself", true);

    /** A packet about a player goes to himself, after the others have got it from the tracker. False if the caller has to do it. */
    public static boolean toItself(final PlayerNumbers numbers, final Packet<?> packet, final ServerPlayer player) {
        final Tape tape = ITSELF.on() && ticking ? here() : null;
        final int number = tape == null || player.connection == null ? -1 : numbers.number(player);
        return number >= 0 && numbers.isCurrent(number, player.connection) && numbers.connections()[number] == player.connection
            && tape.broadcast(numbers, packet, Audience.only(number), player);
    }

    private void write(final Roster roster, final SharedPacket packet, final Audience audience) {
        final int index = this.next(0);
        this.segment.packets[index] = packet;
        this.finish(index, audience, roster);
    }

    /** The same for these players, who are all in one level. */
    public boolean broadcast(final List<ServerPlayer> players, final Packet<?> packet) {
        if (TapeStrip.now() == null && !this.isOpen()) {
            return false;
        }
        final PlayerNumbers numbers = players.get(0).serverLevel().getChunkSource().chunkMap.weft$numbers;
        return this.broadcast(numbers, packet, numbers.audience(players));
    }

    /**
     * The same for a packet of which the server makes one for each of these players.
     *
     * @return false if nobody has got it, also if a plugin with ProtocolLib wants to see it: that may change the packet of one player
     */
    boolean shareOwn(final PlayerNumbers numbers, final Audience audience, final SharedPacket packet) {
        final Roster roster = numbers.roster();
        return TapeStrip.now() == null && mayStandForAll(roster.injections, packet.packet) && SharedPacket.isPlain(packet.packet) && this.broadcast(numbers, ticking ? packet : packet.asNews(), audience, null);
    }

    /** The same for those of these players to whom {@code PlayerList.broadcast} sends it. */
    public boolean broadcast(final ServerLevel level, final ServerPlayer[] players, @Nullable final Player except, final Packet<?> packet) {
        if (TapeStrip.now() == null && !this.isOpen() || !SharedPacket.isPlain(packet)) {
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
    /** Whether one object can stand for the packets that the server makes for each of these players. Not if a plugin with ProtocolLib wants to see them: what it writes into one is meant for one player. */
    public static boolean mayStandForAll(final PlayerNumbers numbers, final Packet<?> packet) {
        return mayStandForAll(numbers.roster().injections, packet);
    }

    static boolean mayStandForAll(@Nullable final weft.compat.protocollib.Injections injections, final Packet<?> packet) {
        return injections == null || injections.ignores(packet);
    }

    /**
     * The same for a packet of which the server makes one for each of these players but one, as for the cracks in a block that somebody digs.
     *
     * @param except the entity that does not get it. Who does not see the player {@code source} does not get it either
     * @return false if nobody has got it, also if everybody needs one of his own, see {@link #mayStandForAll}
     */
    public static boolean sendOwn(final ServerLevel level, final ServerPlayer[] players, final int except, @Nullable final Player source, final java.util.function.Supplier<Packet<?>> packet) {
        final Tape tape = OWN.on() && SWITCH.on() ? here() : null;
        if (tape == null || TapeStrip.now() == null && !tape.isOpen()) {
            return false;
        }
        final PlayerNumbers numbers = level.getChunkSource().chunkMap.weft$numbers;
        final Packet<?> made = packet.get();
        if (!mayStandForAll(numbers, made)) {
            return false;
        }
        final ServerPlayerConnection[] connections = numbers.connections();
        final long[] bits = new long[connections.length >> 6];
        for (final ServerPlayer player : players) {
            if (player.getId() != except && (source == null || player.weft$canSee(source)) && !numbers.add(player, connections, bits)) {
                return false;
            }
        }
        return tape.broadcast(numbers, made, Audience.of(bits), true);
    }

    /** The same for everybody near a place, with the conditions of {@code PlayerList.broadcast}. */
    public boolean broadcast(final List<ServerPlayer> players, @Nullable final Player except, final double x, final double y, final double z, final double radius, final ResourceKey<Level> dimension, final Packet<?> packet) {
        if (TapeStrip.now() == null && !this.isOpen() || !SharedPacket.isPlain(packet)) {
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
    static Audience sendDirect(final Roster roster, final SharedPacket packet, final Audience audience) {
        final long[] bits = new long[audience.words()];
        for (int i = 0; i < bits.length; ++i) {
            final long word = audience.word(i);
            long direct = word & roster.direct.word(i);
            bits[i] = word & ~direct;
            for (; direct != 0L; direct &= direct - 1L) {
                final ServerPlayerConnection player = roster.players[(i << 6) + Long.numberOfTrailingZeros(direct)];
                player.send(player instanceof final ServerGamePacketListenerImpl listener ? packet.object(listener.connection) : packet.packet);
            }
        }
        return Audience.of(bits);
    }

    /** Whether all of these can get a packet as bytes. */
    static boolean takesBytes(final Roster roster, final Audience audience) {
        return usable && audience.words() <= roster.players.length >> 6 && !roster.direct.any(audience) && !roster.wantsPackets.any(audience);
    }

    // Weft start - quiet
    /** Whether a packet about this entity can be written as bytes. ProtocolLib is asked last, the question to it is counted. */
    private static boolean writesMove(final Roster roster, final Audience audience, final int kind, final int id) {
        if (!known) {
            findFormat();
        }
        return takesBytes(roster, audience) && (roster.injections == null || roster.injections.ignores(kind, id, audience));
    }

    /** Whether all these players can be told with one object that an entity comes into their sight, see {@link weft.compat.protocollib.Injections#shares}. */
    public static boolean shares(final PlayerNumbers numbers, final net.minecraft.network.protocol.game.ClientboundBundlePacket packet, final net.minecraft.world.entity.Entity about, final List<ServerPlayer> players) {
        final TapeStrip strip = TapeStrip.now();
        if (strip != null && !strip.knows(numbers)) {
            return false;
        }
        final Roster roster = strip == null ? numbers.roster() : strip.roster;
        if (roster.injections == null) {
            return true;
        }
        final Audience audience = numbers.audience(players);
        return audience != null && audience.words() <= roster.players.length >> 6 && roster.injections.shares(packet, about, audience, ticking, strip != null);
    }

    /** Whether ProtocolLib is there, but does nothing with a bundle that shows this entity to these players, see {@link weft.compat.protocollib.Injections#isQuiet}. The server thread, for what goes out at once. */
    public static boolean isQuiet(final PlayerNumbers numbers, final Packet<?> packet, final net.minecraft.world.entity.Entity about, @Nullable final Audience audience) {
        final Roster roster = TapeStrip.now() == null && audience != null ? numbers.roster() : null;
        return roster != null && roster.injections != null && audience.words() <= roster.players.length >> 6 && roster.injections.isQuiet(packet, about);
    }
    // Weft end - quiet

    /**
     * The packets that make up most of a crowd, without an object for each of them.
     *
     * @param kind one of the constants above, the parameters after the next one depend on it
     * @return false if the caller has to make the packet and send it
     */
    public boolean move(final PlayerNumbers numbers, final Audience audience, final int kind, final int id, final int x, final int y, final int z, final byte yRot, final byte xRot, final boolean onGround) {
        final TapeStrip strip = TapeStrip.now();
        if (strip != null) {
            return strip.move(numbers, audience, kind, id, x, y, z, yRot, xRot, onGround);
        }
        if (!ticking || Team.isRunning() || !this.isOpen()) {
            return false;
        }
        final Roster roster = numbers.roster();
        if (!writesMove(roster, audience, kind, id)) { // Weft - heavy, quiet
            return false;
        }
        final int index = this.next(LARGEST_MOVE);
        this.end = putMove(this.segment.bytes, this.end, kind, id, x, y, z, yRot, xRot, onGround);
        this.finish(index, audience, roster);
        return true;
    }

    public boolean sync(final PlayerNumbers numbers, final Audience audience, final int id, final Vec3 position, final Vec3 delta, final float yRot, final float xRot, final boolean onGround) {
        final TapeStrip strip = TapeStrip.now();
        if (strip != null) {
            return strip.sync(numbers, audience, id, position, delta, yRot, xRot, onGround);
        }
        if (!ticking || Team.isRunning() || !this.isOpen()) {
            return false;
        }
        final Roster roster = numbers.roster();
        if (!writesMove(roster, audience, SYNC, id)) { // Weft - heavy, quiet
            return false;
        }
        final int index = this.next(LARGEST_MOVE);
        this.end = putSync(this.segment.bytes, this.end, id, position, delta, yRot, xRot, onGround);
        this.finish(index, audience, roster);
        return true;
    }

    /** Writes one of these packets with its length. Returns where it ends. */
    static int putMove(final byte[] bytes, final int start, final int kind, final int id, final int x, final int y, final int z, final byte yRot, final byte xRot, final boolean onGround) {
        int at = header(bytes, start, kind, id);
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
        bytes[start] = (byte) (at - start - 1);
        return at;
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
            this.end = putSync(this.segment.bytes, this.end, move.id, move.position, move.delta, move.yRotExact, move.xRotExact, move.onGround);
        } else {
            this.end = putMove(this.segment.bytes, this.end, move.kind, move.id, move.x, move.y, move.z, move.yRot, move.xRot, move.onGround);
        }
        this.finish(index, audience, roster);
    }

    /** The same for a packet that is written as an object. */
    public void writeSeen(final Roster roster, final Audience audience, final Packet<?> packet, final boolean ownObjects) {
        this.write(roster, new SharedPacket(packet, ownObjects), audience);
    }
    // Weft end - heavy

    static int putSync(final byte[] bytes, final int start, final int id, final Vec3 position, final Vec3 delta, final float yRot, final float xRot, final boolean onGround) {
        int at = header(bytes, start, SYNC, id);
        at = writeDouble(bytes, at, position.x);
        at = writeDouble(bytes, at, position.y);
        at = writeDouble(bytes, at, position.z);
        at = writeDouble(bytes, at, delta.x);
        at = writeDouble(bytes, at, delta.y);
        at = writeDouble(bytes, at, delta.z);
        at = writeInt(bytes, at, Float.floatToIntBits(yRot));
        at = writeInt(bytes, at, Float.floatToIntBits(xRot));
        bytes[at++] = (byte) (onGround ? 1 : 0);
        bytes[start] = (byte) (at - start - 1);
        return at;
    }

    private static int header(final byte[] bytes, final int start, final int kind, final int id) {
        int at = start + 1;
        if (compressed) {
            bytes[at++] = 0;
        }
        at = writeVarInt(bytes, at, IDS[kind]);
        return writeVarInt(bytes, at, id);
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
        final Segment last = this.segment;
        last.next = next;
        last.size = this.size;
        this.segment = next;
        this.size = 0;
        this.end = 0;
        this.cut(last);
    }

    /**
     * What everybody has read does not refer to what comes after it any more. The collector looks after old objects rarely, and until then everything that an old one refers to
     * counts as needed, dead or not: one segment that has become old kept all that came after it, and every collection copied them to the old objects again.
     */
    public static final Switch CUT = Switch.of("cutlists", true);
    private final java.util.ArrayDeque<Segment> behind = new java.util.ArrayDeque<>(); // the writing thread: those that somebody may still read

    private void cut(final Segment last) {
        if (!CUT.enabled()) {
            return;
        }
        synchronized (Tape.class) { // a new reader begins with the segment of now, see start()
            this.behind.add(last);
            final long read = TapeReader.passed(this);
            for (Segment segment; (segment = this.behind.peek()) != null && segment.first + segment.size <= read; ) {
                this.behind.remove();
                segment.next = null;
            }
        }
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

    /** Main thread: writes these packets of a strip, none of which is a step of its own. */
    void append(final TapeStrip strip, int from, final int to) {
        final Roster roster = strip.roster;
        weft.compat.protocollib.Round.interrupt(); // Weft - heavy: the same as in next()
        if (Weft.VERIFY || roster.direct.isAny()) {
            for (int i = from; i < to; ++i) {
                this.appendOne(strip, roster, i);
            }
            return;
        }
        while (from < to) {
            final int start = from == 0 ? 0 : strip.ends[from - 1];
            int count = Math.min(to - from, Segment.PACKETS - this.size);
            while (count > 0 && strip.ends[from + count - 1] - start > Segment.BYTES - this.end) {
                count >>= 1;
            }
            if (count == 0) {
                this.turn();
                continue;
            }
            final Segment segment = this.segment;
            final int shift = this.end - start;
            final int bytes = strip.ends[from + count - 1] - start;
            System.arraycopy(strip.bytes, start, segment.bytes, this.end, bytes);
            for (int i = 0, at = this.size; i < count; ++i, ++at) {
                segment.ends[at] = strip.ends[from + i] + shift;
                segment.packets[at] = (SharedPacket) strip.packets[from + i];
                segment.audiences[at] = strip.audiences[from + i];
                segment.rosters[at] = roster;
            }
            this.end += bytes;
            this.size += count;
            this.written += count;
            from += count;
        }
        HEAD.setRelease(this, this.written);
    }

    private void appendOne(final TapeStrip strip, final Roster roster, final int i) {
        final SharedPacket packet = (SharedPacket) strip.packets[i];
        final int start = i == 0 ? 0 : strip.ends[i - 1];
        final int bytes = strip.ends[i] - start;
        Audience audience = strip.audiences[i];
        if (roster.direct.any(audience)) {
            // Something for one of them has to wait in his queue since this was written, so this has to wait there too.
            SharedPacket object = packet;
            for (int number = 0; object == null; ++number) {
                if (audience.contains(number)) {
                    object = new SharedPacket(decode(roster.connections[number].connection, strip.bytes, start, start + bytes), false);
                }
            }
            audience = sendDirect(roster, object, audience);
            if (audience.isEmpty()) {
                return;
            }
        }
        final int index = this.next(bytes);
        System.arraycopy(strip.bytes, start, this.segment.bytes, this.end, bytes);
        this.segment.packets[index] = packet;
        this.end += bytes;
        this.finish(index, audience, roster);
    }

    // ---- handing over

    /**
     * At the end of a tick, by the server thread, when no area runs: every event loop reads the rest of all tapes and flushes. The areas leave that to it: then the network
     * threads have most of their work between the ticks, when nobody waits for a core.
     */
    public static void endTick() {
        ticking = false;
        LoopLoad.tick();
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
        if (!ERRAND.on() || !weft.area.Crew.send(clean ? TELL_CLEAN : TELL)) {
            tell(NetLoops.readers(), clean);
        }
    }

    /** To wake two event loops takes the server thread longer than to tell another thread to do it, which is often awake. */
    private static final Switch ERRAND = Switch.of("tape.errand", true);
    private static final Runnable TELL = () -> tell(NetLoops.readers(), false);
    private static final Runnable TELL_CLEAN = () -> tell(NetLoops.readers(), true);

    /** Off: the server thread wakes every event loop itself, which takes it a few microseconds each. */
    private static final Switch CHAIN = Switch.of("tape.chain", true);

    /** The end of a tick for all event loops. The server thread wakes two of those that sleep, and whichever comes first wakes the others: one of the two can be in a handler of a plugin that waits for something. */
    static void tell(final TapeReader[] readers, final boolean clean) {
        List<TapeReader> idle = null;
        for (final TapeReader reader : readers) {
            if (!clean && !reader.mayHaveConnections()) { // those without players too, from time to time
                continue;
            }
            if (!CHAIN.on() || reader.queue.size() != 0) { // it is awake: to tell it costs nothing
                reader.flushAll(clean);
            } else {
                if (idle == null) {
                    idle = new java.util.ArrayList<>();
                }
                idle.add(reader);
            }
        }
        if (idle == null) {
            return;
        }
        final Wakes wakes = idle.size() <= 2 ? null : new Wakes(idle.subList(2, idle.size()), clean, new java.util.concurrent.atomic.AtomicBoolean());
        for (int i = 0; i < Math.min(2, idle.size()); ++i) {
            final TapeReader reader = idle.get(i);
            if (wakes == null) {
                reader.flushAll(clean);
            } else {
                reader.flushAll(clean, wakes);
            }
        }
    }

    /** By an event loop that has nothing else to do, before it flushes: it wakes those that sleep, unless another one has. They read all that is on the tapes, whoever tells them. */
    private record Wakes(List<TapeReader> others, boolean clean, java.util.concurrent.atomic.AtomicBoolean told) implements Runnable {

        @Override
        public void run() {
            if (this.told.compareAndSet(false, true)) {
                for (final TapeReader other : this.others) {
                    other.flushAll(this.clean);
                }
            }
        }
    }

    /** Between two ticks, by the server thread, when threads of areas have handled packets: what they have written has to be flushed as well, and comes before everything that this thread sends from now on. */
    public static void endRound() {
        boolean any = false;
        boolean soon = false;
        for (final Tape tape : all) {
            if (tape != MAIN && tape.news) {
                tape.news = false;
                soon |= tape.soon;
                tape.soon = false;
                any = true;
            }
        }
        if (any) {
            MAIN.news = true;
            News.addTape(soon);
            handOver();
        }
    }

    /** Between two ticks: flushes what was written since. */
    void flushNews() {
        if (this.news) {
            this.news = false;
            for (final TapeReader reader : NetLoops.readers()) {
                if (reader.mayHaveConnections()) {
                    reader.flushDirty();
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
        return decode(connection, segment.bytes, from, to);
    }

    private static Packet<?> decode(final Connection connection, final byte[] bytes, final int from, final int to) {
        final int start = from + headerLength();
        return (Packet<?>) connection.weft$playProtocol.codec().decode(Unpooled.wrappedBuffer(bytes, start, to - start));
    }

    private void verify(final Segment segment, final int index, final Audience audience, final Roster roster) {
        if (this == MAIN) {
            Verify.check("crowd.order.all", !TapeStrip.waits, () -> "a chunk is late");
        }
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
        final TapeStrip strip = TapeStrip.now();
        if (strip != null) {
            strip.verifyLast(expected, viewers);
        } else if (!viewers.isEmpty()) {
            final int index = this.size - 1;
            if (this.segment.rosters[index].injections != null) this.segment.rosters[index].injections.verifyNobody(expected, this.segment.audiences[index]); // Weft - heavy
            verifyBytes(((ServerGamePacketListenerImpl) viewers.iterator().next()).connection, this.segment.bytes, index == 0 ? 0 : this.segment.ends[index - 1], this.segment.ends[index], expected);
        }
    }

    static void verifyBytes(final Connection connection, final byte[] bytes, final int from, final int to, final Packet<?> expected) {
        final int start = from + headerLength();
        final ByteBuf buffer = Unpooled.buffer();
        @SuppressWarnings("unchecked") final net.minecraft.network.codec.StreamCodec<ByteBuf, Packet<?>> codec
            = (net.minecraft.network.codec.StreamCodec<ByteBuf, Packet<?>>) (Object) connection.weft$playProtocol.codec();
        codec.encode(buffer, expected);
        Verify.check("tape.moves", buffer.equals(Unpooled.wrappedBuffer(bytes, start, to - start)), () -> expected.type().toString());
    }
}
