package ca.spottedleaf.moonrise.patches.chunk_system.player;

import ca.spottedleaf.moonrise.common.misc.AllocatingRateLimiter;
import ca.spottedleaf.moonrise.common.misc.NearbyPlayers;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.patches.chunk_system.level.chunk.ChunkSystemLevelChunk;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkTaskScheduler;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.NewChunkHolder;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.lang.reflect.Field;
import java.util.function.LongUnaryOperator;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.mockito.Mockito;
import org.mockito.stubbing.Answer;
import sun.misc.Unsafe;
import weft.area.AreaMap;

/** One player with a chunk loader of the server, in a world in which chunks are read and become full at times that are known before. */
public final class LoaderPeer {

    private static final Unsafe UNSAFE;

    static {
        try {
            final Field field = Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            UNSAFE = (Unsafe) field.get(null);
        } catch (final ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    public final RegionizedPlayerChunkLoader.PlayerChunkLoaderData loader;
    public final ServerPlayer player;
    /** The chunks that the server began to read for him. */
    public final LongOpenHashSet begun = new LongOpenHashSet();
    /** What the loader is told of the time. */
    public long now;
    /** How far his client wants to see. */
    public int requested;
    /** Whoever asks for a chunk gets an exception. */
    public volatile boolean fails;
    private ChunkPos position;
    private final LongUnaryOperator loadedAt;
    private final LongUnaryOperator fullAt;
    private final Long2ObjectOpenHashMap<LevelChunk> full = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<ProtoChunk> read = new Long2ObjectOpenHashMap<>();

    /**
     * @param loadedAt for a chunk: when it is read
     * @param fullAt when it is full. If that is an odd number it had to be generated
     */
    public LoaderPeer(final int distance, final ChunkPos position, final LongUnaryOperator loadedAt, final LongUnaryOperator fullAt) {
        this.loadedAt = loadedAt;
        this.fullAt = fullAt;
        this.position = position;
        this.requested = distance;
        final RegionizedPlayerChunkLoader.ViewDistanceHolder distances = new RegionizedPlayerChunkLoader.ViewDistanceHolder();
        distances.setTickViewDistance(distance);
        distances.setLoadViewDistance(distance + 1);
        final RegionizedPlayerChunkLoader.ViewDistanceHolder none = new RegionizedPlayerChunkLoader.ViewDistanceHolder();
        final ChunkHolder shown = Mockito.mock(ChunkHolder.class);
        final NewChunkHolder holder = Mockito.mock(NewChunkHolder.class);
        set(NewChunkHolder.class, "vanillaChunkHolder", holder, shown);
        final ChunkHolderManager holders = Mockito.mock(ChunkHolderManager.class, answer(call -> call.getMethod().getName().equals("getChunkHolder") ? holder : null));
        final ChunkTaskScheduler scheduler = Mockito.mock(ChunkTaskScheduler.class, answer(call -> {
            if (call.getMethod().getName().equals("scheduleChunkLoad") || call.getMethod().getName().equals("beginChunkLoadForNonFullSync")) {
                this.begun.add(CoordinateUtils.getChunkKey((int) call.getArgument(0), (int) call.getArgument(1)));
            }
            return null;
        }));
        set(ChunkTaskScheduler.class, "chunkHolderManager", scheduler, holders);
        final NearbyPlayers nearby = Mockito.mock(NearbyPlayers.class);
        final ServerLevel level = Mockito.mock(ServerLevel.class, answer(call -> switch (call.getMethod().getName()) {
            case "weft$chunk", "moonrise$getFullChunkIfLoaded" -> this.full(CoordinateUtils.getChunkKey((int) call.getArgument(0), (int) call.getArgument(1)));
            case "moonrise$getAnyChunkIfLoaded" -> {
                final long chunk = CoordinateUtils.getChunkKey((int) call.getArgument(0), (int) call.getArgument(1));
                final LevelChunk full = this.full(chunk);
                yield full != null ? full : this.read(chunk);
            }
            case "moonrise$getViewDistanceHolder" -> distances;
            case "moonrise$getNearbyPlayers" -> nearby;
            case "moonrise$getChunkTaskScheduler" -> scheduler;
            default -> null;
        }));
        set(ServerLevel.class, "weft$areas", level, new AreaMap(level));
        final ServerPlayerGameMode mode = Mockito.mock(ServerPlayerGameMode.class);
        Mockito.when(mode.getGameModeForPlayer()).thenReturn(GameType.SURVIVAL);
        this.player = Mockito.mock(ServerPlayer.class, answer(call -> switch (call.getMethod().getName()) {
            case "chunkPosition" -> this.position;
            case "moonrise$getViewDistanceHolder" -> none;
            case "requestedViewDistance" -> this.requested;
            case "getScoreboardName" -> "somebody";
            default -> null;
        }));
        set(ServerPlayer.class, "gameMode", this.player, mode);
        this.player.connection = Mockito.mock(ServerGamePacketListenerImpl.class);
        this.loader = new RegionizedPlayerChunkLoader.PlayerChunkLoaderData(level, this.player);
    }

    private static Answer<Object> answer(final Answer<Object> own) {
        return call -> {
            final Object found = own.answer(call);
            return found != null ? found : Mockito.RETURNS_DEFAULTS.answer(call);
        };
    }

    private static void set(final Class<?> owner, final String name, final Object object, final Object value) {
        try {
            UNSAFE.putObject(object, UNSAFE.objectFieldOffset(owner.getDeclaredField(name)), value);
        } catch (final NoSuchFieldException e) {
            throw new IllegalStateException(e);
        }
    }

    private LevelChunk full(final long chunk) {
        if (this.fails) {
            throw new IllegalStateException("of a test");
        }
        if (this.now - this.fullAt.applyAsLong(chunk) < 0L) {
            return null;
        }
        return this.full.computeIfAbsent(chunk, key -> {
            final LevelChunk made = Mockito.mock(LevelChunk.class, answer(call -> switch (call.getMethod().getName()) {
                case "getPersistedStatus" -> ChunkStatus.FULL;
                case "getFullStatus" -> FullChunkStatus.FULL;
                case "getPos" -> new ChunkPos(key);
                default -> null;
            }));
            final boolean[] isDone = {(key * 0x9E3779B97F4A7C15L >>> 61) != 0L}; // one in eight has something left to do
            Mockito.when(((ChunkSystemLevelChunk) made).moonrise$isPostProcessingDone()).thenAnswer(call -> isDone[0]);
            Mockito.doAnswer(call -> isDone[0] = true).when(made).postProcessGeneration(Mockito.any());
            set(made, "locX", CoordinateUtils.getChunkX(key));
            set(made, "locZ", CoordinateUtils.getChunkZ(key));
            return made;
        });
    }

    private static void set(final LevelChunk chunk, final String name, final int value) {
        for (Class<?> owner = LevelChunk.class; owner != null; owner = owner.getSuperclass()) {
            try {
                UNSAFE.putInt(chunk, UNSAFE.objectFieldOffset(owner.getDeclaredField(name)), value);
                return;
            } catch (final NoSuchFieldException e) {
                // a class above
            }
        }
        throw new IllegalStateException(name);
    }

    private ProtoChunk read(final long chunk) {
        if (this.now - this.loadedAt.applyAsLong(chunk) < 0L) {
            return null;
        }
        return this.read.computeIfAbsent(chunk, key -> {
            final ProtoChunk made = Mockito.mock(ProtoChunk.class);
            Mockito.when(made.getPersistedStatus()).thenReturn((this.fullAt.applyAsLong(key) & 1L) == 0L ? ChunkStatus.FULL : ChunkStatus.BIOMES);
            return made;
        });
    }

    /** @param time from which on the limits per second count */
    public void add(final long time) {
        this.now = time;
        this.loader.add();
        for (final String name : new String[] {"chunkSendLimiter", "chunkLoadTicketLimiter", "chunkGenerateTicketLimiter"}) {
            try {
                final Field field = this.loader.getClass().getDeclaredField(name);
                field.setAccessible(true);
                ((AllocatingRateLimiter) field.get(this.loader)).reset(time);
            } catch (final ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    public void remove() {
        this.loader.remove();
    }

    /** He goes there, and the server handles his packet. */
    public void move(final ChunkPos position) {
        this.position = position;
        this.loader.update();
    }

    /** He is there, but the loader does not know it. */
    public void put(final ChunkPos position) {
        this.position = position;
    }

    public ChunkPos position() {
        return this.position;
    }

    /** What the loop over the players does with him, as Paper does it. */
    public void tick() {
        this.loader.update();
        this.loader.updateQueues(this.now);
    }

    /** The same after {@link weft.kinds.LandAhead}. Returns whether his turn was over with that. */
    public boolean tickServed() {
        if (this.loader.weft$tickServed(this.now)) {
            return true;
        }
        this.tick();
        return false;
    }

    public LongOpenHashSet sent() {
        return this.loader.getSentChunksRaw();
    }
}
