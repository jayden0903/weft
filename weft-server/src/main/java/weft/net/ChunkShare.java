package weft.net;

import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.common.misc.NearbyPlayers;
import ca.spottedleaf.moonrise.patches.starlight.light.SWMRNibbleArray;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.papermc.paper.antixray.ChunkPacketBlockController;
import io.papermc.paper.antixray.ChunkPacketBlockControllerAntiXray;
import it.unimi.dsi.fastutil.longs.Long2IntLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ReferenceLinkedOpenHashMap;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import javax.annotation.Nullable;
import net.minecraft.network.Connection;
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

/**
 * The expensive parts of chunk packets, kept for a moment because players who join or walk together need the same chunks.
 * One per level, for the main thread and the threads of a {@link ChunkSends}.
 *
 * <p>Blocks, biomes and light can be changed from many places, by plugins even past the methods meant for it. So nothing
 * tells this cache about changes: before a part is used again it is compared with the chunk.</p>
 *
 * <p>Every player gets a packet object of his own, with his own heightmaps and block entities. The arrays with blocks and
 * light in it are shared. Plugins that look at packets on their way to the client may change them, so
 * {@link #write} gives a packet its own arrays as soon as there is a handler that the server did not add.</p>
 */
public final class ChunkShare {

    public static final Switch SWITCH = Switch.of("chunkshare", true);
    /** Also sends the same compressed bytes to all of them. */
    private static final Switch FRAMES = Switch.of("chunkframes", true);

    private static final int MAX_CHUNKS = 256;
    private static final int MAX_UNUSED_TICKS = 40;

    /** Where so many players are, somebody comes, dies or returns all the time: the chunks around them are kept for longer. About 100 KB each. */
    private static final int CROWD = 16;
    private static final int MAX_CHUNKS_OF_CROWD = Integer.getInteger("weft.chunkshare.crowdChunks", 640);
    private static final int MAX_UNUSED_TICKS_OF_CROWD = 1200;

    private final Long2ReferenceLinkedOpenHashMap<Entry> entries = new Long2ReferenceLinkedOpenHashMap<>(); // the last used one is last
    private final Long2ReferenceLinkedOpenHashMap<Entry> ofCrowd = new Long2ReferenceLinkedOpenHashMap<>(); // the same, a chunk is in one of them
    /** Chunks that were sent to somebody who was the only one to see them, and when. */
    private final Long2IntLinkedOpenHashMap alone = new Long2IntLinkedOpenHashMap();
    private int tick;

    /** Once per tick: chunks nobody needed for a while are dropped. */
    public void tick() {
        ++this.tick;
        dropUntil(this.entries, this.tick - MAX_UNUSED_TICKS);
        dropUntil(this.ofCrowd, this.tick - MAX_UNUSED_TICKS_OF_CROWD);
    }

    private static void dropUntil(final Long2ReferenceLinkedOpenHashMap<Entry> entries, final int tick) {
        while (!entries.isEmpty() && entries.get(entries.firstLongKey()).lastUsed < tick) {
            entries.removeFirst();
        }
    }

    /** The packet for a player who may see all blocks, or null if it has to be made the normal way. */
    @Nullable
    public ClientboundLevelChunkWithLightPacket packet(final ServerGamePacketListenerImpl listener, final LevelChunk chunk) {
        final ServerLevel level = (ServerLevel) chunk.getLevel();
        final Entry entry = mayShare(level, listener) ? this.entry(level, chunk) : null;
        if (entry == null) {
            return null; // nobody else to share it with
        }
        entry.refresh(level, chunk);
        return entry.packet(level, chunk);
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
            entries.removeFirst();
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
                frame.verify("chunkframes", channel, pipeline, packet);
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

        /** Whatever has changed since the last time is made again. */
        void refresh(final ServerLevel level, final LevelChunk chunk) {
            final boolean sameBlocks = this.blocks != null && this.blocks.matches(chunk);
            final boolean sameLight = this.light != null && this.light.matches(chunk);
            if (!sameBlocks || !sameLight) {
                // Take the state before the data is copied: if another thread changes something in between, it does not
                // match next time and is copied again.
                final Blocks blocks = sameBlocks ? this.blocks : new Blocks(chunk);
                final Light light = sameLight ? this.light : new Light(chunk);
                if (!sameBlocks) {
                    blocks.buffer = ClientboundLevelChunkPacketData.weft$blockData(chunk);
                }
                if (!sameLight) {
                    light.data = new ClientboundLightUpdatePacketData(chunk.getPos(), level.getLightEngine(), null, null);
                }
                this.blocks = blocks;
                this.light = light;
                this.frame = null;
            }
            if (chunk.getBlockEntities().isEmpty() && FRAMES.enabled()) {
                if (this.heights == null || !this.heights.matches(chunk)) {
                    this.heights = new Heights(chunk);
                    this.frame = null;
                }
                if (this.frame == null) {
                    this.frame = new SharedFrame(ClientboundLevelChunkWithLightPacket.weft$create(chunk, this.blocks.buffer, this.light.data).weft$copyWith(this.heights.data));
                }
            }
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
            final String difference = LightData.difference(packet.getLightData(), chunk.getPos(), level.getLightEngine(), null, null);
            // If the light no longer matches, a light thread has changed it since the packet was made.
            Verify.check("chunkshare.light", difference == null || !this.light.matches(chunk), () -> difference + " of chunk " + chunk.getPos());
        }
    }

    /** Everything that {@code LevelChunkSection.write} reads. */
    private static final class Blocks {

        private final LevelChunkSection[] sections;
        private final int[] blockCounts;
        private final Container[] states;
        private final Container[] biomes;
        private byte[] buffer;

        Blocks(final LevelChunk chunk) {
            this.sections = chunk.getSections().clone();
            this.blockCounts = new int[this.sections.length];
            this.states = new Container[this.sections.length];
            this.biomes = new Container[this.sections.length];
            for (int i = 0; i < this.sections.length; ++i) {
                final LevelChunkSection section = this.sections[i];
                this.blockCounts[i] = section.weft$nonEmptyBlocks();
                this.states[i] = new Container(section.states);
                this.biomes[i] = new Container((PalettedContainer<?>) section.getBiomes());
            }
        }

        boolean matches(final LevelChunk chunk) {
            final LevelChunkSection[] sections = chunk.getSections();
            if (sections.length != this.sections.length) {
                return false;
            }
            for (int i = 0; i < sections.length; ++i) {
                final LevelChunkSection section = sections[i];
                if (section != this.sections[i] || section.weft$nonEmptyBlocks() != this.blockCounts[i]
                    || !this.states[i].matches(section.states) || !this.biomes[i].matches((PalettedContainer<?>) section.getBiomes())) {
                    return false;
                }
            }
            return true;
        }
    }

    /** A palette only ever gets new entries at its end, so for the same data object its size tells whether it changed. */
    private static final class Container {

        private final PalettedContainer.Data<?> data;
        private final int paletteSize;
        private final long[] storage;

        Container(final PalettedContainer<?> container) {
            this.data = container.data;
            this.paletteSize = this.data.palette().getSize();
            this.storage = this.data.storage().getRaw().clone();
        }

        boolean matches(final PalettedContainer<?> container) {
            return container.data == this.data && this.data.palette().getSize() == this.paletteSize && Arrays.equals(this.data.storage().getRaw(), this.storage);
        }
    }

    /** What {@link LightData} reads. Light that clients can see has a version. */
    private static final class Light {

        private final boolean hasSky;
        private final SWMRNibbleArray[] sky;
        private final SWMRNibbleArray[] block;
        private final int[] versions;
        private ClientboundLightUpdatePacketData data;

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
