package weft.net;

import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.common.misc.NearbyPlayers;
import ca.spottedleaf.moonrise.patches.starlight.light.SWMRNibbleArray;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.papermc.paper.antixray.ChunkPacketBlockController;
import io.papermc.paper.antixray.ChunkPacketBlockControllerAntiXray;
import it.unimi.dsi.fastutil.longs.Long2IntLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ReferenceLinkedOpenHashMap;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import javax.annotation.Nullable;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.levelgen.Heightmap;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.kinds.LandAhead;

/**
 * The expensive parts of chunk packets, kept for a moment because players who join or walk together need the same chunks.
 * One per level, for the main thread and the threads of a {@link ChunkSends}.
 *
 * <p>Blocks, biomes and light can be changed from many places, by plugins even past the methods meant for it. So nothing
 * tells this cache about changes: before a part is used again it is compared with the chunk. For blocks and biomes that is
 * a look at which data each section has, see {@link Blocks}.</p>
 *
 * <p>Every player gets a packet object of his own, with his own heightmaps and block entities. The arrays with blocks and
 * light in it are shared. Plugins that look at packets on their way to the client may change them, so
 * {@link #write} gives a packet its own arrays as soon as there is a handler that the server did not add.</p>
 */
public final class ChunkShare {

    public static final Switch SWITCH = Switch.of("chunkshare", true);
    /** Also sends the same compressed bytes to all of them. */
    private static final Switch FRAMES = Switch.of("chunkframes", true);
    /** Remembers which data a section had instead of a copy of it, and makes only the bytes of the sections that have changed. */
    private static final Switch LENT = Switch.of("chunkshare.lent", true);
    /** The kept light is that of the chunk itself, not a copy: whoever changes it changes another array then, see {@link SWMRNibbleArray#weft$lentNibble}. */
    private static final Switch LENT_LIGHT = Switch.of("chunkshare.lentlight", true);
    private static final boolean BOTH = Weft.AB && LENT.tested(); // in an A/B test each side has to find what it needs
    /** With {@link #LENT}: how many sections of a chunk are compared by their content each time all the same. */
    private static final int COMPARED = 2;
    /** Somebody writes into the storage of a section behind the back of its container: from now on all sections are compared by their content. */
    static volatile boolean written;

    private static final int MAX_CHUNKS = 256;
    private static final int MAX_UNUSED_TICKS = 40;

    /**
     * Where so many players are, somebody comes, dies or returns all the time: the chunks around them are kept for longer. About 100 KB each, half of that with {@link #LENT}.
     * A crowd on a field of 200 x 400 blocks with a view distance of 10 sees 1,600 chunks.
     */
    private static final int CROWD = 16;
    private static final int MAX_CHUNKS_OF_CROWD = Integer.getInteger("weft.chunkshare.crowdChunks", LENT.enabled() ? mostOfCrowd(Runtime.getRuntime().maxMemory()) : 640);
    private static final int MAX_UNUSED_TICKS_OF_CROWD = 1200;

    private final Long2ReferenceLinkedOpenHashMap<Entry> entries = new Long2ReferenceLinkedOpenHashMap<>(); // the last used one is last
    private final Long2ReferenceLinkedOpenHashMap<Entry> ofCrowd = new Long2ReferenceLinkedOpenHashMap<>(); // the same, a chunk is in one of them
    /** Chunks that were sent to somebody who was the only one to see them, and when. */
    private final Long2IntLinkedOpenHashMap alone = new Long2IntLinkedOpenHashMap();
    private int tick;

    // for the log and the tests, not exact with several threads
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final int LOG = Integer.getInteger("weft.chunkshare.log", 0); // ticks
    private static long asked;
    private static long created;
    private static long dropped;
    private static long blocksMade;
    static long sectionsMade;
    private static long lightMade;
    private static long framesMade;

    /** At most about 2 % of the heap: 640 chunks with less than 2.5 GB, 1,024 with 4 GB, 2,048 with 8 GB and more. */
    static int mostOfCrowd(final long heap) {
        return (int) Math.clamp(heap >> 22, 640L, 2048L);
    }

    /** Once per tick: chunks nobody needed for a while are dropped. */
    public void tick() {
        ++this.tick;
        if (LOG != 0 && this.tick % LOG == 0 && asked != 0L) {
            LOGGER.info("[weft-chunkshare] chunks asked for {}, new here {}, dropped because of others {}, bytes of blocks made {} ({} sections), of light {}, frames {}; kept {} and {} of a crowd (at most {}) with {} KB",
                asked, created, dropped, blocksMade, sectionsMade, lightMade, framesMade, this.entries.size(), this.ofCrowd.size(), MAX_CHUNKS_OF_CROWD, (bytes(this.entries) + bytes(this.ofCrowd)) >> 10);
            asked = created = dropped = blocksMade = sectionsMade = lightMade = framesMade = 0L;
        }
        dropUntil(this.entries, this.tick - MAX_UNUSED_TICKS);
        dropUntil(this.ofCrowd, this.tick - MAX_UNUSED_TICKS_OF_CROWD);
    }

    private static void dropUntil(final Long2ReferenceLinkedOpenHashMap<Entry> entries, final int tick) {
        while (!entries.isEmpty() && entries.get(entries.firstLongKey()).lastUsed < tick) {
            entries.removeFirst();
        }
    }

    /** For the log: the arrays that live only because of this cache. */
    private static long bytes(final Long2ReferenceLinkedOpenHashMap<Entry> entries) {
        long bytes = 0L;
        for (final Entry entry : entries.values()) {
            bytes += entry.bytes();
        }
        return bytes;
    }

    /** The packet for a player who may see all blocks, or null if it has to be made the normal way. */
    @Nullable
    public ClientboundLevelChunkWithLightPacket packet(final ServerGamePacketListenerImpl listener, final LevelChunk chunk) {
        final ServerLevel level = (ServerLevel) chunk.getLevel();
        final Entry entry = mayShare(level, listener) ? this.entry(level, chunk) : null;
        if (entry == null) {
            return null; // nobody else to share it with
        }
        if (LandAhead.HELPER.enabled()) {
            synchronized (entry) { // the helper may be at it
                entry.refresh(level, chunk);
                return entry.packet(level, chunk);
            }
        }
        entry.refresh(level, chunk);
        return entry.packet(level, chunk);
    }

    /**
     * The helper of {@link LandAhead}, before the server thread is going to send this chunk: whatever has changed of the blocks and of the light is made again now. The server thread still compares it, and if something has
     * changed since then it makes it itself. Nothing for a chunk that nobody has asked for yet.
     */
    public void ahead(final ServerLevel level, final LevelChunk chunk) {
        if (!SWITCH.on() || !LENT.on() || BOTH) {
            return; // without lent sections the blocks could change while they are read
        }
        final Entry entry = this.known(chunk.getPos().longKey);
        if (entry != null) {
            entry.ahead(level, chunk);
        }
    }

    @Nullable
    private synchronized Entry known(final long key) {
        final Entry entry = this.ofCrowd.get(key);
        return entry != null ? entry : this.entries.get(key);
    }

    /** Whether this player may get packets that share their arrays. */
    public static boolean mayShare(final ServerLevel level, final ServerGamePacketListenerImpl listener) {
        final ChunkPacketBlockController controller = level.chunkPacketBlockController;
        return !(controller != ChunkPacketBlockController.NO_OPERATION_INSTANCE && controller.getClass() != ChunkPacketBlockControllerAntiXray.class
            || !LightData.isServerEngine(level.getLightEngine())
            || listener.getClass() != ServerGamePacketListenerImpl.class || !StockPipeline.isServerConnection(listener.connection)
            || listener.connection.channel == null || !StockPipeline.isStockChannel(listener.connection.channel)
            && !listener.connection.weft$door.letsPast(listener.connection.channel, ClientboundLevelChunkWithLightPacket.class)); // ProtocolLib is there, but nobody asked it for chunks
    }

    /** The place of a chunk. Null if there is nobody to share it with. */
    @Nullable
    public synchronized Entry entry(final ServerLevel level, final LevelChunk chunk) {
        final long key = chunk.getPos().longKey;
        Entry entry = this.ofCrowd.getAndMoveToLast(key);
        if (entry == null) {
            entry = this.entries.getAndMoveToLast(key);
            final NearbyPlayers.TrackedChunk nearby = level.moonrise$getNearbyPlayers().weft$getChunkRaw(chunk.locX, chunk.locZ);
            final ReferenceList<ServerPlayer> players = nearby == null ? null : nearby.getPlayers(NearbyPlayers.NearbyMapType.VIEW_DISTANCE);
            final int count = players == null ? 0 : players.size();
            if (count >= CROWD && MAX_CHUNKS_OF_CROWD > 0) {
                this.entries.remove(key);
                entry = add(this.ofCrowd, key, entry, MAX_CHUNKS_OF_CROWD);
            } else if (entry == null) {
                if (count >= 2) {
                    entry = add(this.entries, key, null, MAX_CHUNKS);
                } else if (this.wasWanted(level, key)) {
                    entry = add(this.ofCrowd, key, null, MAX_CHUNKS_OF_CROWD);
                } else {
                    return null;
                }
            }
        }
        entry.lastUsed = this.tick;
        return entry;
    }

    /** On a level with many players: whether a chunk that only one of them sees was sent not long ago. At the edge of a crowd that happens again and again. */
    private boolean wasWanted(final ServerLevel level, final long chunk) {
        if (level.players().size() < CROWD || MAX_CHUNKS_OF_CROWD == 0) {
            return false;
        }
        if (this.alone.containsKey(chunk) && this.tick - this.alone.remove(chunk) <= MAX_UNUSED_TICKS_OF_CROWD) {
            return true;
        }
        if (this.alone.size() >= MAX_CHUNKS_OF_CROWD) {
            this.alone.removeFirstInt();
        }
        this.alone.putAndMoveToLast(chunk, this.tick);
        return false;
    }

    private static Entry add(final Long2ReferenceLinkedOpenHashMap<Entry> entries, final long key, @Nullable final Entry known, final int most) {
        if (entries.size() >= most) {
            ++dropped;
            entries.removeFirst();
        }
        if (known == null) {
            ++created;
        }
        final Entry entry = known == null ? new Entry() : known;
        entries.putAndMoveToLast(key, entry);
        return entry;
    }

    /**
     * On the event loop, instead of {@code channel.write}.
     *
     * @return null if the caller has to write the packet, which then is safe to show to other handlers
     */
    @Nullable
    public static ChannelFuture write(final Connection connection, final Channel channel, final ClientboundLevelChunkWithLightPacket packet, final boolean flush) throws Exception {
        if (!packet.weft$isShared()) {
            return null;
        }
        final StockPipeline pipeline = StockPipeline.inspect(connection, channel);
        if (pipeline == null) {
            packet.weft$unshare();
            return null;
        }
        final SharedFrame frame = packet.weft$frame();
        if (frame == null || !FRAMES.on()) {
            return null;
        }
        final ChannelFuture future = frame.write(channel, pipeline);
        if (future != null) {
            if (Weft.VERIFY) {
                // that of a single player reads the heightmaps of the chunk when it is written, and the main thread may have set a block since it was made
                frame.verify("chunkframes", channel, pipeline, packet.weft$copyWith((ClientboundLevelChunkWithLightPacket)frame.packet()));
            }
            if (flush) {
                channel.flush();
            }
        }
        return future;
    }

    /**
     * What is kept of a chunk. While several threads send chunks, the world does not change. So the first thread that needs the chunk compares it, the others wait for that, and all make
     * their packets of what is there then.
     */
    public static final class Entry {

        private static final VarHandle CLAIMED;

        static {
            try {
                CLAIMED = MethodHandles.lookup().findVarHandle(Entry.class, "claimed", int.class);
            } catch (final ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        /** The last pass in which some thread began to compare the chunk, and the last in which one was done with that. */
        private volatile int claimed;
        private volatile int ready;

        private int lastUsed;
        private Blocks blocks;
        private Light light;
        private Heights heights;
        private SharedFrame frame; // of the three above

        /** Any thread of a pass: compares the chunk if nobody has begun with that in this pass. */
        public void prepare(final ServerLevel level, final LevelChunk chunk, final int pass) {
            final int before = this.claimed;
            if (before != pass && CLAIMED.compareAndSet(this, before, pass)) {
                this.refresh(level, chunk);
                this.ready = pass;
            }
        }

        /** Whether the thread that compares the chunk in this pass is done with that. */
        boolean isReady(final int pass) {
            return this.ready == pass;
        }

        /** Any thread of a pass, after {@link #prepare}. False if the thread that compares the chunk has failed. */
        boolean await(final int pass, final BooleanSupplier failed) {
            while (this.ready != pass) {
                if (failed.getAsBoolean()) {
                    return false;
                }
                Thread.onSpinWait();
            }
            return true;
        }

        /** See {@link ChunkShare#ahead}. The heightmaps and the block entities are up to the server thread. */
        synchronized void ahead(final ServerLevel level, final LevelChunk chunk) {
            if (!chunk.weft$readByOthers && Blocks.mayBeLent(chunk.getSections())) { // else somebody may have written past the containers, and only the server thread is sure to see that
                try {
                    this.refresh(level, chunk, false);
                } catch (final RuntimeException ignored) {
                    // nothing was kept of it. The server thread makes it again, and if that fails too it says so
                }
            }
        }

        /** Whatever has changed since the last time is made again. */
        void refresh(final ServerLevel level, final LevelChunk chunk) {
            ++asked;
            final boolean all = chunk.weft$readByOthers;
            if (all) {
                chunk.weft$readByOthers = false;
            }
            this.refresh(level, chunk, all);
            if (chunk.getBlockEntities().isEmpty() && FRAMES.enabled()) {
                if (this.heights == null || !this.heights.matches(chunk)) {
                    this.heights = new Heights(chunk);
                    this.frame = null;
                }
                if (this.frame == null) {
                    ++framesMade;
                    this.frame = new SharedFrame(ClientboundLevelChunkWithLightPacket.weft$create(chunk, this.blocks.buffer, this.light.data).weft$copyWith(this.heights.data));
                }
            }
        }

        /** Blocks, biomes and light. */
        private void refresh(final ServerLevel level, final LevelChunk chunk, final boolean all) {
            final Blocks known = this.blocks;
            final boolean sameBlocks = known != null && known.matches(chunk.getSections(), all);
            final boolean sameLight = this.light != null && this.light.matches(chunk);
            if (!sameBlocks || !sameLight) {
                // Take the state before the data is copied: if another thread changes something in between, it does not
                // match next time and is copied again.
                final Blocks blocks = sameBlocks ? known : new Blocks(chunk.getSections(), known);
                final Light light = sameLight ? this.light : new Light(chunk);
                if (!sameBlocks) {
                    ++blocksMade;
                    if (blocks.lent) {
                        blocks.measure(known);
                    }
                    if (blocks.lent && LENT.on()) {
                        blocks.write(known);
                    } else {
                        blocks.buffer = ClientboundLevelChunkPacketData.weft$blockData(chunk);
                    }
                }
                if (!sameLight) {
                    ++lightMade;
                    light.data = LENT_LIGHT.on() && LightData.SWITCH.on() ? ClientboundLightUpdatePacketData.weft$lent(chunk.getPos(), level.getLightEngine()) : null;
                    light.lent = light.data != null;
                    if (light.data == null) {
                        light.data = new ClientboundLightUpdatePacketData(chunk.getPos(), level.getLightEngine(), null, null);
                    }
                }
                this.blocks = blocks;
                this.light = light;
                this.frame = null;
            }
        }

        long bytes() {
            long bytes = this.frame == null ? 0L : this.frame.size();
            if (this.blocks != null) {
                bytes += this.blocks.bytes();
            }
            if (this.light != null && !this.light.lent) {
                bytes += 2048L * (this.light.data.getSkyUpdates().size() + this.light.data.getBlockUpdates().size());
            }
            return bytes;
        }

        /** After {@link #refresh}. */
        ClientboundLevelChunkWithLightPacket packet(final ServerLevel level, final LevelChunk chunk) {
            final ClientboundLevelChunkWithLightPacket packet;
            if (chunk.getBlockEntities().isEmpty()) {
                packet = ClientboundLevelChunkWithLightPacket.weft$create(chunk, this.blocks.buffer, this.light.data);
                if (FRAMES.enabled()) {
                    packet.weft$setFrame(this.frame);
                }
            } else {
                synchronized (this) { // one thread at a time asks a block entity
                    packet = ClientboundLevelChunkWithLightPacket.weft$create(chunk, this.blocks.buffer, this.light.data);
                }
            }
            if (Weft.VERIFY) {
                this.verify(level, chunk, packet);
            }
            return packet;
        }

        private void verify(final ServerLevel level, final LevelChunk chunk, final ClientboundLevelChunkWithLightPacket packet) {
            final byte[] blocks = ClientboundLevelChunkPacketData.weft$blockData(chunk);
            Verify.check("chunkshare.blocks", Arrays.equals(blocks, this.blocks.buffer), () -> chunk.getPos().toString());
            Verify.check("chunkshare.heights", packet.weft$frame() == null || this.heights.matches(chunk), () -> chunk.getPos().toString());
            final String difference = LightData.difference(packet.getLightData(), chunk.getPos(), level.getLightEngine(), null, null);
            // If the light no longer matches, a light thread has changed it since the packet was made.
            Verify.check("chunkshare.light", difference == null || !this.light.matches(chunk), () -> difference + " of chunk " + chunk.getPos());
        }
    }

    private static final VarHandle LONGS = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.BIG_ENDIAN);

    /**
     * Everything that {@code LevelChunkSection.write} reads.
     *
     * <p>{@link #lent}: the sections have lent their data ({@link PalettedContainer#weft$lend}). Nobody writes into lent data, a section that is changed gets a copy of it first. So as long as a
     * section has the same data, nothing of it has changed, and no copy is needed to find that out. Only a plugin that takes the storage out of a container and writes into that would not be
     * noticed at once; for its sake a few sections are compared with the bytes that were made of them each time, and all of them after somebody has made a packet of the chunk in another way: whoever
     * writes like that has to tell the players who see the chunk, with {@code World.refreshChunk} or a packet of his own.</p>
     */
    static final class Blocks {

        final boolean lent;
        private final LevelChunkSection[] sections;
        private final int[] blockCounts;
        private final Container[] states;
        private final Container[] biomes;
        byte[] buffer;
        // if lent
        private int[] starts; // where the bytes of each section begin, and the end
        private int compared;

        Blocks(final LevelChunkSection[] sections, @Nullable final Blocks known) {
            this.sections = sections.clone();
            this.blockCounts = new int[this.sections.length];
            this.states = new Container[this.sections.length];
            this.biomes = new Container[this.sections.length];
            this.lent = mayBeLent(this.sections);
            for (int i = 0; i < this.sections.length; ++i) {
                final LevelChunkSection section = this.sections[i];
                this.blockCounts[i] = section.weft$nonEmptyBlocks();
                if (this.lent && LENT.on() && known != null && known.lent && known.isAt(section, i, true)) {
                    this.states[i] = known.states[i];
                    this.biomes[i] = known.biomes[i];
                } else {
                    this.states[i] = new Container(section.states, this.lent);
                    this.biomes[i] = new Container((PalettedContainer<?>) section.getBiomes(), this.lent);
                }
            }
        }

        private static boolean mayBeLent(final LevelChunkSection[] sections) {
            if (!LENT.enabled() || written) {
                return false;
            }
            for (final LevelChunkSection section : sections) {
                if (!section.weft$plain || section.getBiomes().getClass() != PalettedContainer.class) {
                    return false;
                }
            }
            return true;
        }

        /** @param all whether each section is compared by its content */
        boolean matches(final LevelChunkSection[] sections, final boolean all) {
            if (sections.length != this.sections.length) {
                return false;
            }
            final boolean byData = this.lent && (!BOTH || LENT.on());
            for (int i = 0; i < sections.length; ++i) {
                if (!this.isAt(sections[i], i, byData)) {
                    return false;
                }
            }
            if (byData) {
                for (int i = all || written ? sections.length : COMPARED; i > 0; --i) {
                    this.compared = this.compared + 1 < sections.length ? this.compared + 1 : 0;
                    if (!this.hasContent(this.compared)) {
                        written = true;
                        return false;
                    }
                }
            }
            return true;
        }

        private boolean isAt(final LevelChunkSection section, final int i, final boolean byData) {
            return section == this.sections[i] && section.weft$nonEmptyBlocks() == this.blockCounts[i]
                && this.states[i].matches(section.states, byData) && this.biomes[i].matches((PalettedContainer<?>) section.getBiomes(), byData);
        }

        /** Whether the bytes of a section are still made of what its containers hold. */
        private boolean hasContent(final int i) {
            final int end = this.starts[i + 1];
            return this.biomes[i].wrote(this.buffer, end) && this.states[i].wrote(this.buffer, end - this.biomes[i].data.getSerializedSize());
        }

        /** Where the bytes of each section are going to be. */
        void measure(@Nullable final Blocks known) {
            final int count = this.sections.length;
            this.starts = new int[count + 1];
            int size = 0;
            for (int i = 0; i < count; ++i) {
                this.starts[i] = size;
                size += this.isKnown(known, i) ? known.starts[i + 1] - known.starts[i] : Short.BYTES + this.states[i].data.getSerializedSize() + this.biomes[i].data.getSerializedSize();
            }
            this.starts[count] = size;
        }

        /** Makes the bytes, for a section that has not changed from the ones that are known. */
        void write(@Nullable final Blocks known) {
            this.buffer = new byte[this.starts[this.sections.length]];
            final FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.wrappedBuffer(this.buffer));
            for (int i = 0; i < this.sections.length; ++i) {
                if (this.isKnown(known, i)) {
                    System.arraycopy(known.buffer, known.starts[i], this.buffer, this.starts[i], known.starts[i + 1] - known.starts[i]);
                } else {
                    ++sectionsMade;
                    // of the data that was lent, not of what the section has by now: so the bytes always belong to what is compared next time
                    out.writerIndex(this.starts[i]);
                    out.writeShort(this.blockCounts[i]);
                    this.states[i].write(out, this.buffer);
                    this.biomes[i].write(out, this.buffer);
                    if (out.writerIndex() != this.starts[i + 1]) {
                        throw new IllegalStateException("Section " + i + " has another size than it said");
                    }
                }
            }
        }

        /** The bytes of the packet, and the storages that no section uses, or not any more. */
        long bytes() {
            long bytes = this.buffer.length;
            for (int i = 0; i < this.sections.length; ++i) {
                bytes += this.states[i].bytes(this.sections[i].states) + this.biomes[i].bytes((PalettedContainer<?>) this.sections[i].getBiomes());
            }
            return bytes;
        }

        /** Whether the constructor has found that this section is as it was. */
        private boolean isKnown(@Nullable final Blocks known, final int i) {
            return known != null && known.lent && i < known.states.length && this.states[i] == known.states[i] && this.biomes[i] == known.biomes[i] && this.blockCounts[i] == known.blockCounts[i];
        }
    }

    private static final class Container {

        private final PalettedContainer.Data<?> data;
        /** Null if the data is lent. */
        @Nullable
        private final long[] storage;
        /** A palette only ever gets new entries at its end, so for the same data object its size tells whether it changed. */
        private final int paletteSize;

        Container(final PalettedContainer<?> container, final boolean lent) {
            this.data = lent ? container.weft$lend() : container.data;
            this.paletteSize = this.data.palette().getSize();
            this.storage = lent && !BOTH ? null : this.data.storage().getRaw().clone();
        }

        long bytes(final PalettedContainer<?> container) {
            final long own = this.storage == null ? 0L : (long) this.storage.length * Long.BYTES;
            return container.data == this.data ? own : own + (long) this.data.storage().getRaw().length * Long.BYTES;
        }

        boolean matches(final PalettedContainer<?> container, final boolean byData) {
            return container.data == this.data && (byData || this.data.palette().getSize() == this.paletteSize && Arrays.equals(this.data.storage().getRaw(), this.storage));
        }

        /** The same bytes as {@code Data.write}. */
        void write(final FriendlyByteBuf out, final byte[] bytes) {
            final long[] raw = this.data.storage().getRaw();
            out.writeByte(this.data.storage().getBits());
            this.data.palette().write(out);
            out.writeVarInt(raw.length);
            int at = out.writerIndex();
            for (final long word : raw) {
                LONGS.set(bytes, at, word);
                at += Long.BYTES;
            }
            out.writerIndex(at);
        }

        /** Whether these bytes are what {@link #write} would write. The storage is the last part of it. */
        boolean wrote(final byte[] bytes, final int end) {
            final long[] raw = this.data.storage().getRaw();
            int at = end - raw.length * Long.BYTES;
            for (final long word : raw) {
                if ((long) LONGS.get(bytes, at) != word) {
                    return false;
                }
                at += Long.BYTES;
            }
            return this.data.palette().getSize() == this.paletteSize;
        }
    }

    /** What {@link LightData} reads. Light that clients can see has a version. */
    private static final class Light {

        private final boolean hasSky;
        private final SWMRNibbleArray[] sky;
        private final SWMRNibbleArray[] block;
        private final int[] versions;
        private ClientboundLightUpdatePacketData data;
        /** The arrays in it belong to the chunk, see {@link #LENT_LIGHT}. */
        private boolean lent;

        Light(final LevelChunk chunk) {
            this.hasSky = LightData.hasSky(chunk);
            this.sky = chunk.starlight$getSkyNibbles().clone();
            this.block = chunk.starlight$getBlockNibbles().clone();
            this.versions = new int[this.sky.length + this.block.length];
            for (int i = 0; i < this.versions.length; ++i) {
                this.versions[i] = (i < this.sky.length ? this.sky[i] : this.block[i - this.sky.length]).weft$version;
            }
        }

        boolean matches(final LevelChunk chunk) {
            return this.hasSky == LightData.hasSky(chunk) && this.matches(chunk.starlight$getSkyNibbles(), this.sky, 0)
                && this.matches(chunk.starlight$getBlockNibbles(), this.block, this.sky.length);
        }

        private boolean matches(final SWMRNibbleArray[] now, final SWMRNibbleArray[] then, final int offset) {
            if (now.length != then.length) {
                return false;
            }
            for (int i = 0; i < now.length; ++i) {
                if (now[i] != then[i] || now[i].weft$version != this.versions[offset + i]) {
                    return false;
                }
            }
            return true;
        }
    }

    /** Copies of the heightmaps that clients get. A packet of its own reads the live ones, as in Paper. */
    private static final class Heights {

        private final Map<Heightmap.Types, long[]> data = new EnumMap<>(Heightmap.Types.class);

        Heights(final LevelChunk chunk) {
            for (final Map.Entry<Heightmap.Types, Heightmap> entry : chunk.getHeightmaps()) {
                if (entry.getKey().sendToClient()) {
                    this.data.put(entry.getKey(), entry.getValue().getRawData().clone());
                }
            }
        }

        boolean matches(final LevelChunk chunk) {
            int count = 0;
            for (final Map.Entry<Heightmap.Types, Heightmap> entry : chunk.getHeightmaps()) {
                if (entry.getKey().sendToClient()) {
                    ++count;
                    if (!Arrays.equals(entry.getValue().getRawData(), this.data.get(entry.getKey()))) {
                        return false;
                    }
                }
            }
            return count == this.data.size();
        }
    }
}
