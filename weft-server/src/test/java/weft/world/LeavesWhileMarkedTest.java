package weft.world;

import ca.spottedleaf.moonrise.common.misc.NearbyPlayers;
import ca.spottedleaf.moonrise.patches.chunk_system.player.RegionizedPlayerChunkLoader;
import java.lang.reflect.Method;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import weft.entity.Unsafely;
import weft.area.Area;
import weft.area.Crew;
import weft.spawn.MobLedger;
import weft.spawn.SpawnLoop;

import static org.junit.jupiter.api.Assertions.assertFalse;

/** A player leaves the level in the scheduled ticks, at the moment when the other thread is about to mark him. */
class LeavesWhileMarkedTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** The control: he is looked up before the server thread has begun to take him out. */
    @Test
    void whoIsLookedUpBefore() throws Exception {
        this.leaves(false);
    }

    @Test
    void whoIsLookedUpMeanwhile() throws Exception {
        this.leaves(true);
    }

    private void leaves(final boolean meanwhile) throws Exception {
        final ServerLevel level = Mockito.mock(ServerLevel.class);
        final java.util.Map<Long, ca.spottedleaf.moonrise.patches.chunk_system.level.chunk.ChunkData> chunks = new java.util.concurrent.ConcurrentHashMap<>();
        Mockito.when(level.moonrise$requestChunkData(Mockito.anyLong())).thenAnswer(call -> chunks.computeIfAbsent(call.getArgument(0), any -> new ca.spottedleaf.moonrise.patches.chunk_system.level.chunk.ChunkData()));
        Mockito.when(level.moonrise$getChunkData(Mockito.anyLong())).thenAnswer(call -> chunks.get((Long)call.getArgument(0)));
        Mockito.when(level.moonrise$releaseChunkData(Mockito.anyLong())).thenAnswer(call -> chunks.get((Long)call.getArgument(0)));
        Mockito.when(level.getSectionsCount()).thenReturn(24);
        final ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup lookup = Mockito.mock(ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup.class);
        Mockito.when(level.moonrise$getEntityLookup()).thenReturn(lookup);
        final ServerChunkCache source = Mockito.mock(ServerChunkCache.class);
        final ChunkMap map = Mockito.mock(ChunkMap.class);
        Unsafely.set(ChunkMap.class, "weft$numbers", map, new weft.net.PlayerNumbers());
        Unsafely.set(ServerChunkCache.class, "chunkMap", source, map);
        Mockito.when(level.getChunkSource()).thenReturn(source);
        Mockito.when(source.weft$spawnsIn(Mockito.any())).thenReturn(true);
        Unsafely.set(ServerLevel.class, "weft$mobLedger", level, Mockito.mock(MobLedger.class));
        final NearbyPlayers nearby = new NearbyPlayers(level);
        Mockito.when(level.moonrise$getNearbyPlayers()).thenReturn(nearby);

        final Area area = Mockito.mock(Area.class);
        Unsafely.set(Area.class, "level", area, level);
        final SpawnLoop spawning = Mockito.mock(SpawnLoop.class);
        Mockito.when(spawning.mayMarkAhead()).thenReturn(true);
        Mockito.when(area.spawnLoop()).thenReturn(spawning);
        final TickTable table = new TickTable(level, new RandomTicks(level, RandomSource.create(1L)), area);
        Mockito.when(area.table()).thenReturn(table);
        Unsafely.set(ServerLevel.class, "weft$tickTable", level, table); // only asked whether there is one

        final ServerPlayer player = Mockito.mock(ServerPlayer.class);
        Mockito.when(player.chunkPosition()).thenReturn(new ChunkPos(0, 0));
        Unsafely.set(Entity.class, "position", player, Vec3.ZERO);
        Unsafely.set(Entity.class, "level", player, level);
        Unsafely.set(ServerPlayer.class, "weft$viewerState", player, new weft.net.ViewerState());
        final RegionizedPlayerChunkLoader.PlayerChunkLoaderData data = Unsafely.allocate(RegionizedPlayerChunkLoader.PlayerChunkLoaderData.class);
        Unsafely.set(RegionizedPlayerChunkLoader.PlayerChunkLoaderData.class, "lastTickDistance", data, 5);
        Unsafely.set(RegionizedPlayerChunkLoader.PlayerChunkLoaderData.class, "lastLoadDistance", data, 7);
        Mockito.when(player.moonrise$getChunkLoader()).thenReturn(data);
        nearby.addPlayer(player);
        nearby.weft$visitAround(player, table::mark); // the marks of the last tick
        Mockito.when(area.players()).thenReturn(List.of(player));

        // the step before he is looked up: here it lasts until he is on his way out
        Mockito.doAnswer(call -> {
            for (final long end = System.nanoTime() + 1_000_000_000L; meanwhile && player.weft$nearby != null && System.nanoTime() < end; ) {
                Thread.sleep(1L);
            }
            if (meanwhile) Thread.sleep(50L);
            return null;
        }).when(source).weft$giveSpawnRange(player);

        final LoopAhead ahead = table.ahead();
        final Method offer = LoopAhead.class.getDeclaredMethod("offer");
        offer.setAccessible(true);
        final java.lang.reflect.Field owner = Crew.class.getDeclaredField("owner");
        owner.setAccessible(true);
        final Thread server = new Thread(() -> {
            try {
                owner.set(null, Thread.currentThread());
                offer.invoke(ahead);
                final Thread other = new Thread(ahead, "other");
                other.setDaemon(true);
                other.start();
                Thread.sleep(300L); // it has begun with him
                nearby.removePlayer(player);
            } catch (final ReflectiveOperationException | InterruptedException e) {
                throw new AssertionError(e);
            }
        }, "server");
        server.setDaemon(true);
        server.start();
        server.join(10_000L);
        if (server.isAlive()) {
            Thread.getAllStackTraces().forEach((thread, stack) -> {
                if (thread.getName().equals("server") || thread.getName().equals("other")) {
                    System.out.println(thread.getName() + " " + thread.getState());
                    for (int i = 0; i < Math.min(8, stack.length); ++i) System.out.println("    " + stack[i]);
                }
            });
        }
        assertFalse(server.isAlive(), "the server stands still");
        owner.set(null, null);
    }
}
