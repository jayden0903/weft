package weft.state;

import ca.spottedleaf.concurrentutil.map.ConcurrentLong2ReferenceChainedHashTable;
import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.common.misc.Delayed26WayDistancePropagator3D;
import ca.spottedleaf.moonrise.common.misc.NearbyPlayers;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.patches.chunk_system.level.chunk.ChunkData;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.ChunkEntitySlices;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup;
import ca.spottedleaf.moonrise.patches.chunk_system.player.RegionizedPlayerChunkLoader;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkTaskScheduler;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.stream.Collectors;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiSection;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.Snowball;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerScoreEntry;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.ScoreHolder;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import weft.entity.ClassInfo;
import weft.entity.Crowd;
import weft.entity.Surroundings;
import weft.entity.Unsafely;
import weft.world.TickTable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The tables that several areas use: each entry has one thread that writes it, and others read everything all the time. */
class HammerTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    // ---- entities

    /** A level without a server. Each writer has 4 x 4 chunks, one behind the other. */
    private static final class Lookup extends EntityLookup {
        Lookup(final Level level) {
            super(level, null);
        }

        @Override protected Boolean blockTicketUpdates() { return null; }
        @Override protected void setBlockTicketUpdates(final Boolean value) { }
        @Override protected void checkThread(final int chunkX, final int chunkZ, final String reason) { }
        @Override protected void checkThread(final Entity entity, final String reason) { }
        @Override protected void onEmptySlices(final int chunkX, final int chunkZ) { this.entitySectionUnload(chunkX, chunkZ); }
        @Override protected void entitySectionChangeCallback(final Entity entity, final int a, final int b, final int c, final int d, final int e, final int f) { }
        @Override protected void addEntityCallback(final Entity entity) { }
        @Override protected void removeEntityCallback(final Entity entity) { }
        @Override protected void entityStartLoaded(final Entity entity) { }
        @Override protected void entityEndLoaded(final Entity entity) { }
        @Override protected void entityStartTicking(final Entity entity) { }
        @Override protected void entityEndTicking(final Entity entity) { }
        @Override protected boolean screenEntity(final Entity entity, final boolean fromDisk, final boolean event) { return true; }

        @Override
        protected ChunkEntitySlices createEntityChunk(final int chunkX, final int chunkZ, final boolean transientChunk) {
            final ChunkEntitySlices slices = new ChunkEntitySlices(this.world, chunkX, chunkZ, FullChunkStatus.ENTITY_TICKING, new ChunkData(), -4, 19);
            this.addChunk(chunkX, chunkZ, slices);
            return slices;
        }
    }

    private static ServerLevel level() throws ReflectiveOperationException {
        final ServerLevel level = Unsafely.allocate(ServerLevel.class);
        Unsafely.set(Level.class, "minSectionY", level, -4);
        Unsafely.set(Level.class, "maxSectionY", level, 19);
        Unsafely.set(ServerLevel.class, "weft$areas", level, new weft.area.AreaMap(level));
        level.moonrise$setEntityLookup(new Lookup(level));
        return level;
    }

    private static final AABB SMALL = new AABB(0.0, 0.0, 0.0, 0.25, 0.25, 0.25);
    private static int ids;

    private static <T extends Entity> T entity(final ServerLevel level, final Class<T> clazz, final EntityType<?> type) {
        try {
            final T entity = Unsafely.allocate(clazz);
            Unsafely.set(Entity.class, "level", entity, level);
            Unsafely.set(Entity.class, "type", entity, type);
            Unsafely.set(Entity.class, "id", entity, ++ids);
            Unsafely.set(Entity.class, "uuid", entity, new UUID(1L, ids));
            Unsafely.set(Entity.class, "bb", entity, SMALL);
            Unsafely.set(Entity.class, "position", entity, Vec3.ZERO);
            Unsafely.set(Entity.class, "weft$classInfo", entity, ClassInfo.of(clazz));
            Unsafely.set(Entity.class, "isHardColliding", entity, clazz == Boat.class);
            return entity;
        } catch (final ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** Somewhere in the chunks of the writer, or in the first four of them. */
    private static void place(final Entity entity, final int writer, final SplittableRandom random, final int width) {
        try {
            final double x = random.nextDouble(1.0, 16.0 * width - 1.0);
            final double y = random.nextDouble(-60.0, 300.0);
            final double z = random.nextDouble(1.0, 16.0 * width - 1.0) + 64.0 * writer;
            Unsafely.set(Entity.class, "position", entity, new Vec3(x, y, z));
            Unsafely.set(Entity.class, "blockPosition", entity, BlockPos.containing(x, y, z));
            entity.setBoundingBox(SMALL.move(x, y, z));
        } catch (final NoSuchFieldException e) {
            throw new AssertionError(e);
        }
    }

    private static void move(final Entity entity, final int writer, final SplittableRandom random, final int width) {
        place(entity, writer, random, width);
        try {
            ((net.minecraft.world.level.entity.EntityInLevelCallback)Unsafely.get(Entity.class, "levelCallback", entity)).onMove();
        } catch (final NoSuchFieldException e) {
            throw new AssertionError(e);
        }
    }

    private static AABB all(final int writer) {
        return new AABB(0.0, -64.0, 64.0 * writer, 64.0, 320.0, 64.0 * (writer + 1)).deflate(0.1);
    }

    /** Entities walk through chunks that come and go with them. A search has to find each of them once, wherever it is just now. */
    @Test
    void everySearchFindsWhoIsThere() throws ReflectiveOperationException {
        final ServerLevel level = level();
        final Lookup lookup = (Lookup)level.moonrise$getEntityLookup();
        final int staying = 40;
        final List<List<Entity>> stay = new ArrayList<>();
        final SplittableRandom first = new SplittableRandom(1L);
        final Hammer hammer = new Hammer("entities");
        for (int i = 0; i < Hammer.WRITERS; ++i) {
            final int writer = i;
            final List<Entity> own = new ArrayList<>();
            for (int j = 0; j < staying; ++j) {
                final Entity entity = j % 4 == 0 ? entity(level, Boat.class, EntityType.OAK_BOAT) : entity(level, ItemEntity.class, EntityType.ITEM);
                place(entity, writer, first, 4);
                assertTrue(lookup.addNewEntity(entity));
                own.add(entity);
            }
            stay.add(own);
            final List<Entity> passing = new ArrayList<>();
            hammer.writer(random -> {
                move(own.get(random.nextInt(staying)), writer, random, random.nextInt(8) == 0 ? 1 : 4);
                if (random.nextInt(4) != 0) {
                    return;
                }
                if (passing.size() < 20 && random.nextBoolean()) {
                    final Entity entity;
                    synchronized (HammerTest.class) {
                        entity = random.nextBoolean() ? entity(level, Snowball.class, EntityType.SNOWBALL) : entity(level, ItemEntity.class, EntityType.EGG);
                    }
                    place(entity, writer, random, 4);
                    assertTrue(lookup.addNewEntity(entity));
                    passing.add(entity);
                } else if (!passing.isEmpty()) {
                    remove(passing.remove(random.nextInt(passing.size())));
                }
            });
        }
        hammer.readers(random -> {
            final int writer = random.nextInt(Hammer.WRITERS);
            final List<Entity> expected = stay.get(writer);
            final AABB box = all(writer);
            final List<Entity> found = new ArrayList<>();
            switch (random.nextInt(6)) {
                case 0 -> lookup.getEntities((Entity)null, box, found, entity -> true);
                case 1 -> {
                    lookup.getEntities(ItemEntity.class, null, box, found, entity -> true);
                    expectOnly(found, expected.stream().filter(entity -> entity instanceof ItemEntity).toList());
                    return;
                }
                case 2 -> {
                    lookup.getEntities(EntityType.ITEM, box, found, entity -> true);
                    expectOnly(found, expected.stream().filter(entity -> entity instanceof ItemEntity).toList());
                    return;
                }
                case 3 -> {
                    lookup.getHardCollidingEntities(null, box, found, null);
                    expectOnly(found, expected.stream().filter(entity -> entity instanceof Boat).toList());
                    return;
                }
                case 4 -> {
                    final int chunkZ = 4 * writer;
                    final int before = lookup.weft$movesBefore();
                    final boolean none = lookup.weft$hasNone(Boat.class, 0, chunkZ, 3, chunkZ + 3);
                    if ((before & 1) == 0 && lookup.weft$movesAfter() == before) {
                        assertFalse(none);
                    }
                    return;
                }
                default -> {
                    final Entity one = expected.get(random.nextInt(staying));
                    assertSame(one, lookup.get(one.getId()));
                    assertSame(one, lookup.get(one.getUUID()));
                    return;
                }
            }
            expectOnly(found, expected);
        });
        hammer.go();

        final Set<Entity> really = new HashSet<>();
        for (final Entity entity : lookup.getAll()) {
            assertTrue(really.add(entity));
        }
        Hammer.onTickThread(() -> {
            for (int writer = 0; writer < Hammer.WRITERS; ++writer) {
                assertTrue(really.containsAll(stay.get(writer)));
                final int own = writer;
                for (final Class<? extends Entity> clazz : List.of(Boat.class, ItemEntity.class, Snowball.class, Entity.class)) {
                    for (int x = 0; x < 4; ++x) {
                        for (int z = 4 * own; z < 4 * own + 4; ++z) {
                            final int chunkX = x;
                            final int chunkZ = z;
                            final boolean none = really.stream().noneMatch(entity -> clazz.isInstance(entity) && entity.blockPosition().getX() >> 4 == chunkX && entity.blockPosition().getZ() >> 4 == chunkZ);
                            assertEquals(none, lookup.weft$hasNone(clazz, x, z, x, z), "the counts of " + clazz + " in " + x + " " + z);
                        }
                    }
                }
            }
        });
        new ArrayList<>(really).forEach(HammerTest::remove);
        for (final short count : (short[])Unsafely.get(Crowd.class, "counts", lookup.weft$crowd)) {
            assertEquals(0, count, "the crowd counts somebody who is not there");
        }
    }

    private static void remove(final Entity entity) {
        try {
            Unsafely.set(Entity.class, "removalReason", entity, Entity.RemovalReason.DISCARDED);
            ((net.minecraft.world.level.entity.EntityInLevelCallback)Unsafely.get(Entity.class, "levelCallback", entity)).onRemove(Entity.RemovalReason.DISCARDED);
        } catch (final NoSuchFieldException e) {
            throw new AssertionError(e);
        }
    }

    /** All that stay have to be there, nobody twice. */
    private static void expectOnly(final List<? extends Entity> found, final List<Entity> staying) {
        final Set<Entity> once = new HashSet<>();
        for (final Entity entity : found) {
            assertNotNull(entity);
            assertTrue(once.add(entity), "found twice");
        }
        for (final Entity entity : staying) {
            if (!once.contains(entity)) {
                throw new AssertionError("not found: " + entity.getClass() + " at " + entity.position() + " box " + entity.getBoundingBox() + ", found " + once.size());
            }
        }
    }

    /** An obstacle moves up and down, whoever asks for the space around both ends has to hear of it. */
    @Test
    void theCrowdNeverLosesAnObstacle() throws ReflectiveOperationException {
        final ServerLevel level = level();
        final Lookup lookup = (Lookup)level.moonrise$getEntityLookup();
        final Hammer hammer = new Hammer("crowd");
        for (int i = 0; i < Hammer.WRITERS; ++i) {
            final Entity boat = entity(level, Boat.class, EntityType.OAK_BOAT);
            final double z = 5.0 + 64.0 * i;
            Unsafely.set(Entity.class, "blockPosition", boat, BlockPos.containing(5.0, 64.0, z));
            boat.setBoundingBox(SMALL.move(5.0, 64.0, z));
            lookup.addNewEntity(boat);
            hammer.writer(random -> boat.setBoundingBox(SMALL.move(5.0, 64.0 + random.nextInt(12), z)));
        }
        final ThreadLocal<Entity> asking = ThreadLocal.withInitial(() -> entity(level, ItemEntity.class, EntityType.ITEM));
        hammer.readers(random -> assertFalse(Crowd.hasNoObstacle(asking.get(), new AABB(4.0, 63.0, 0.0, 6.0, 77.0, 10.0).move(0.0, 0.0, 64.0 * random.nextInt(Hammer.WRITERS)))));
        hammer.go();
    }

    // ---- players

    /** Players run about, all of them near the same chunks. Two of each writer stand still: they are in the lists of their chunks at any time. */
    @Test
    void nearbyPlayersAreNeverForgotten() throws ReflectiveOperationException {
        final ServerLevel level = level();
        Unsafely.set(Level.class, "chunkData", level, new ConcurrentLong2ReferenceChainedHashTable<>());
        Unsafely.set(ServerLevel.class, "playerTickingRequests", level, new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap());
        final ChunkTaskScheduler scheduler = Unsafely.allocate(ChunkTaskScheduler.class);
        final ChunkHolderManager holders = Unsafely.allocate(ChunkHolderManager.class);
        Unsafely.set(ChunkHolderManager.class, "chunkHolders", holders, new ConcurrentLong2ReferenceChainedHashTable<>());
        Unsafely.set(ChunkTaskScheduler.class, "chunkHolderManager", scheduler, holders);
        Unsafely.set(ServerLevel.class, "chunkTaskScheduler", level, scheduler);
        final net.minecraft.server.level.ServerChunkCache source = Unsafely.allocate(net.minecraft.server.level.ServerChunkCache.class);
        final net.minecraft.server.level.ChunkMap chunkMap = Unsafely.allocate(net.minecraft.server.level.ChunkMap.class);
        Unsafely.set(net.minecraft.server.level.ChunkMap.class, "weft$numbers", chunkMap, new weft.net.PlayerNumbers());
        Unsafely.set(net.minecraft.server.level.ServerChunkCache.class, "chunkMap", source, chunkMap);
        Unsafely.set(ServerLevel.class, "chunkSource", level, source);
        final NearbyPlayers nearby = new NearbyPlayers(level);
        final Hammer hammer = new Hammer("nearby players");
        final List<ServerPlayer> standing = new ArrayList<>();
        for (int i = 0; i < Hammer.WRITERS; ++i) {
            final List<ServerPlayer> own = new ArrayList<>();
            for (int j = 0; j < 4; ++j) {
                final ServerPlayer player = entity(level, ServerPlayer.class, EntityType.PLAYER);
                final RegionizedPlayerChunkLoader.PlayerChunkLoaderData data = Unsafely.allocate(RegionizedPlayerChunkLoader.PlayerChunkLoaderData.class);
                Unsafely.set(RegionizedPlayerChunkLoader.PlayerChunkLoaderData.class, "lastTickDistance", data, 5);
                Unsafely.set(RegionizedPlayerChunkLoader.PlayerChunkLoaderData.class, "lastLoadDistance", data, 7);
                Unsafely.set(ServerPlayer.class, "chunkLoader", player, data);
                Unsafely.set(ServerPlayer.class, "weft$viewerState", player, new weft.net.ViewerState());
                Unsafely.set(Entity.class, "chunkPosition", player, new net.minecraft.world.level.ChunkPos(i, j));
                Hammer.onTickThread(() -> nearby.addPlayer(player));
                (j < 2 ? standing : own).add(player);
            }
            hammer.writer(random -> {
                final ServerPlayer player = own.get(random.nextInt(own.size()));
                try {
                    Unsafely.set(Entity.class, "chunkPosition", player, new net.minecraft.world.level.ChunkPos(random.nextInt(-6, 7), random.nextInt(-6, 7)));
                } catch (final NoSuchFieldException e) {
                    throw new AssertionError(e);
                }
                if (random.nextInt(10) == 0) {
                    nearby.removePlayer(player);
                    nearby.addPlayer(player);
                } else {
                    nearby.tickPlayer(player);
                }
            });
        }
        final NearbyPlayers.NearbyMapType[] types = {NearbyPlayers.NearbyMapType.GENERAL_REALLY_SMALL, NearbyPlayers.NearbyMapType.TICK_VIEW_DISTANCE, NearbyPlayers.NearbyMapType.VIEW_DISTANCE,
            NearbyPlayers.NearbyMapType.SPAWN_RANGE};
        hammer.readers(random -> {
            final ServerPlayer player = standing.get(random.nextInt(standing.size()));
            final NearbyPlayers.NearbyMapType type = types[random.nextInt(types.length)];
            final int x = player.chunkPosition().x + random.nextInt(-2, 3);
            final int z = player.chunkPosition().z + random.nextInt(-2, 3);
            final ReferenceList<ServerPlayer> list = random.nextBoolean() ? nearby.getPlayersByChunk(x, z, type) : nearby.weft$getChunkRaw(x, z).getPlayers(type);
            assertNotNull(list, "no list");
            boolean found = false;
            final ServerPlayer[] players = list.getRawDataUnchecked();
            final Set<ServerPlayer> once = new HashSet<>();
            for (int i = 0, size = list.size(); i < size; ++i) {
                assertNotNull(players[i]);
                assertTrue(once.add(players[i]));
                found |= players[i] == player;
            }
            assertTrue(found, "a player is missing in his own chunk");
        });
        hammer.go();
        Hammer.onTickThread(nearby::clear);
        assertEquals(0, ((it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap)Unsafely.get(ServerLevel.class, "playerTickingRequests", level)).values().intStream().sum());
    }

    // ---- points of interest

    @SuppressWarnings("unchecked")
    @Test
    void pointsOfInterestAreReadWhileOthersChange() {
        final List<Holder<PoiType>> types = BuiltInRegistries.POINT_OF_INTEREST_TYPE.listElements().limit(5).map(type -> (Holder<PoiType>)type).toList();
        final Hammer hammer = new Hammer("points of interest");
        final List<PoiSection> sections = new ArrayList<>();
        for (int i = 0; i < Hammer.WRITERS; ++i) {
            final PoiSection section = new PoiSection(() -> { });
            for (int j = 0; j < 16; ++j) {
                section.add(new BlockPos(j, 0, 0), types.get(j % types.size()));
            }
            sections.add(section);
            final Set<Integer> others = new HashSet<>();
            hammer.writer(random -> {
                final int number = random.nextInt(200);
                final BlockPos pos = new BlockPos(number & 15, 1 + (number >> 4), 3);
                if (others.add(number)) {
                    section.add(pos, types.get(random.nextInt(types.size())));
                } else {
                    others.remove(number);
                    section.remove(pos);
                }
            });
        }
        hammer.readers(random -> {
            final PoiSection section = sections.get(random.nextInt(sections.size()));
            final Set<BlockPos> once = new HashSet<>();
            section.getRecords(type -> true, PoiManager.Occupancy.ANY).map(PoiRecord::getPos).forEach(pos -> assertTrue(once.add(pos), "twice"));
            for (int j = 0; j < 16; ++j) {
                assertTrue(once.contains(new BlockPos(j, 0, 0)), "missing");
                assertTrue(section.exists(new BlockPos(j, 0, 0), type -> true), "missing in the table");
            }
        });
        hammer.go();
    }

    /** Sources come and go beside one that stays: near it the level can not be lower than what it gives. */
    @Test
    void theVillageDistanceIsNeverTooLow() {
        final Delayed26WayDistancePropagator3D distances = new Delayed26WayDistancePropagator3D();
        for (int i = 0; i < 4; ++i) {
            distances.setSource(20 * i, 0, 0, 7);
        }
        distances.propagateUpdates();
        final Set<Long> sources = new HashSet<>();
        final Hammer hammer = new Hammer("village distance");
        for (int i = 0; i < Hammer.WRITERS; ++i) {
            hammer.writer(random -> {
                synchronized (distances) {
                    final long key = CoordinateUtils.getChunkSectionKey(random.nextInt(-10, 70), random.nextInt(-4, 5), random.nextInt(1, 9));
                    if (sources.add(key)) {
                        distances.setSource(key, 7);
                    } else {
                        sources.remove(key);
                        distances.removeSource(key);
                    }
                }
                distances.weft$propagateShared();
            });
        }
        hammer.readers(random -> {
            final int x = random.nextInt(-6, 7);
            final int y = random.nextInt(-3, 4);
            distances.weft$propagateShared();
            final int level = distances.weft$getLevelShared(CoordinateUtils.getChunkSectionKey(20 * random.nextInt(4) + x, y, 0));
            assertTrue(level >= 7 - Math.max(Math.abs(x), Math.abs(y)) && level <= 7, "level " + level);
        });
        hammer.go();
        distances.propagateUpdates();
        for (int i = 0; i < 4; ++i) {
            sources.add(CoordinateUtils.getChunkSectionKey(20 * i, 0, 0));
        }
        for (int x = -12; x < 72; ++x) {
            for (int z = -3; z < 12; ++z) {
                int expected = 0;
                for (final long source : sources) {
                    expected = Math.max(expected, 7 - Math.max(Math.max(Math.abs(CoordinateUtils.getChunkSectionX(source) - x), Math.abs(CoordinateUtils.getChunkSectionY(source))),
                        Math.abs(CoordinateUtils.getChunkSectionZ(source) - z)));
                }
                assertEquals(expected, distances.getLevel(x, 0, z));
            }
        }
    }

    // ---- blocks

    private static final int KINDS = 700; // so that every sort of palette has its turn

    private static PalettedContainer<BlockState> section() {
        return new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES, null);
    }

    /** Each place only ever has states whose number fits to it. The section starts empty again and again, so that its palette grows while others read. */
    @SuppressWarnings("unchecked")
    @Test
    void everyBlockIsWhole() {
        final PalettedContainer<BlockState>[] sections = new PalettedContainer[Hammer.WRITERS];
        final VarHandle section = MethodHandles.arrayElementVarHandle(PalettedContainer[].class);
        final Hammer hammer = new Hammer("blocks");
        for (int i = 0; i < Hammer.WRITERS; ++i) {
            final int writer = i;
            sections[i] = section();
            hammer.writer(random -> {
                final PalettedContainer<BlockState> states = section();
                section.setRelease(sections, writer, states);
                for (int j = 0; j < 3000; ++j) {
                    final int place = random.nextInt(4096);
                    states.set(place & 15, place >> 8, place >> 4 & 15, Block.stateById(1 + place % 7 + 7 * random.nextInt(1 + j * KINDS / 3000 / 7 + 1)));
                }
            });
        }
        hammer.readers(random -> {
            final PalettedContainer<BlockState> states = (PalettedContainer<BlockState>)section.getAcquire(sections, random.nextInt(Hammer.WRITERS));
            for (int j = 0; j < 200; ++j) {
                final int place = random.nextInt(4096);
                final BlockState state = states.get(place & 15, place >> 8, place >> 4 & 15);
                assertNotNull(state);
                assertTrue(state.isAir() || (Block.getId(state) - 1) % 7 == place % 7, "a block of another place");
            }
        });
        hammer.go();
    }

    /**
     * What an entity remembers of the blocks around it, see {@link Surroundings}: either the numbers say afterwards that something has changed, or it is what is there.
     * One thread writes as {@code LevelChunkSection.setBlockState} does, the others read, then all of them look at what they have.
     */
    @SuppressWarnings("unchecked")
    @Test
    void whatIsRememberedIsTrueOrKnownToBeOld() throws Throwable {
        final MethodHandles.Lookup access = MethodHandles.privateLookupIn(Surroundings.class, MethodHandles.lookup());
        final var watch = access.findStatic(Surroundings.class, "watch", java.lang.invoke.MethodType.methodType(void.class, PalettedContainer.class, int.class));
        final var number = access.findStatic(Surroundings.class, "sectionNumber", java.lang.invoke.MethodType.methodType(int.class, int.class, int.class, int.class));
        final int[] stamps = (int[])access.findStaticVarHandle(Surroundings.class, "STAMPS", int[].class).get();
        final VarHandle stamp = MethodHandles.arrayElementVarHandle(int[].class);
        final int section = (int)number.invokeExact(3, 4, 5);
        final int slot = section & (1 << 14) - 1;
        final int readers = Hammer.READERS;
        final BlockState[] kinds = new BlockState[20];
        for (int i = 0; i < kinds.length; ++i) {
            kinds[i] = Block.stateById(i + 1);
        }
        final PalettedContainer<BlockState>[] states = new PalettedContainer[] {section()};
        final CyclicBarrier barrier = new CyclicBarrier(readers + 1, () -> { });
        final long end = System.nanoTime() + 2_000_000L * Long.getLong("hammer.ms", 300L);
        final boolean[] over = new boolean[1];
        final long[] counts = new long[3];
        final List<Thread> threads = new ArrayList<>();
        final java.util.concurrent.atomic.AtomicReference<Throwable> wrong = new java.util.concurrent.atomic.AtomicReference<>();
        for (int i = 0; i < readers; ++i) {
            final int reader = i;
            final Thread thread = new Thread(() -> {
                final SplittableRandom random = new SplittableRandom(reader);
                final BlockState[] remembered = new BlockState[32];
                try {
                    while (true) {
                        barrier.await();
                        if (over[0]) {
                            return;
                        }
                        final PalettedContainer<BlockState> now = states[0];
                        for (int spin = random.nextInt(200); spin > 0; --spin) {
                            Thread.onSpinWait();
                        }
                        if (now.weft$section == 0) {
                            watch.invokeExact(now, section);
                        }
                        final int before = (int)stamp.getAcquire(stamps, slot);
                        for (int j = 0; j < remembered.length; ++j) {
                            remembered[j] = now.get(j & 15, j >> 4, 0);
                        }
                        barrier.await();
                        final boolean same = (int)stamp.getAcquire(stamps, slot) == before;
                        for (int j = 0; same && j < remembered.length; ++j) {
                            assertSame(now.get(j & 15, j >> 4, 0), remembered[j], "an old block, and nobody has said so");
                        }
                        synchronized (counts) {
                            ++counts[same ? 1 : 2];
                        }
                        barrier.await();
                    }
                } catch (final Throwable thrown) {
                    wrong.compareAndSet(null, thrown);
                    barrier.reset();
                }
            }, "surroundings " + i);
            thread.setDaemon(true);
            threads.add(thread);
            thread.start();
        }
        final SplittableRandom random = new SplittableRandom(99L);
        try {
            while (true) {
                states[0] = section();
                over[0] = System.nanoTime() > end;
                barrier.await();
                if (over[0]) {
                    break;
                }
                for (int j = random.nextInt(6); j > 0; --j) {
                    final int place = random.nextInt(32);
                    final BlockState state = kinds[random.nextInt(kinds.length)];
                    synchronized (states[0]) {
                        final BlockState old = states[0].getAndSet(place & 15, place >> 4, 0, state);
                        if (states[0].weft$section != 0) {
                            Surroundings.blockChanged(states[0].weft$section, old, state);
                        }
                    }
                    ++counts[0];
                }
                barrier.await();
                barrier.await();
            }
        } catch (final java.util.concurrent.BrokenBarrierException stopped) {
            // the reason is in wrong
        }
        for (final Thread thread : threads) {
            thread.join(5000L);
        }
        System.out.printf("%-28s 1 writer  %,12d changes   %d readers %,12d still good, %,d known to be old%n", "surroundings", counts[0], readers, counts[1], counts[2]);
        if (wrong.get() != null) {
            throw new AssertionError(wrong.get());
        }
        assertTrue(counts[1] > 0L && counts[2] > 0L);
    }

    // ---- the chunk loop

    /** Areas count the ticking blocks of their chunks, others come and go. When all are at rest again every chunk has its own row with its own numbers. */
    @Test
    void theRowsOfTheTickTableBelongToTheirChunks() throws ReflectiveOperationException {
        final ServerLevel level = level();
        final TickTable table = new TickTable(level, new weft.world.RandomTicks(level, RandomSource.create(1L)));
        Unsafely.set(ServerLevel.class, "weft$tickTable", level, table);
        final Hammer hammer = new Hammer("tick table");
        final List<LevelChunk> all = new ArrayList<>();
        final Set<LevelChunk> there = java.util.concurrent.ConcurrentHashMap.newKeySet();
        final int chunksOfOne = 64;
        for (int i = 0; i < Hammer.WRITERS; ++i) {
            final List<LevelChunk> own = new ArrayList<>();
            for (int j = 0; j < chunksOfOne; ++j) {
                final LevelChunk chunk = chunk(level, j & 7, 16 * i + (j >> 3));
                own.add(chunk);
                if (j % 3 != 0) {
                    table.add(chunk);
                    there.add(chunk);
                }
            }
            all.addAll(own);
            hammer.writer(random -> {
                final LevelChunk chunk = own.get(random.nextInt(chunksOfOne));
                switch (random.nextInt(16)) {
                    case 0 -> {
                        if (there.add(chunk)) {
                            table.add(chunk);
                        } else {
                            there.remove(chunk);
                            table.remove(chunk);
                        }
                    }
                    case 1 -> {
                        if (chunk.weft$row >= 0) {
                            table.reachChanged(chunk);
                        }
                    }
                    default -> {
                        if (chunk.weft$row >= 0) {
                            chunk.weft$randomTickHazard = random.nextDouble();
                            table.blocksCounted(chunk);
                            final int row = chunk.weft$row;
                            assertSame(chunk, table.chunk(row));
                            assertEquals(chunk.weft$randomTickHazard, ((double[])get(table, "blockRisk"))[row]);
                        }
                    }
                }
            });
        }
        hammer.readers(random -> {
            final LevelChunk chunk = all.get(random.nextInt(all.size()));
            final int row = chunk.weft$row;
            if (row >= 0) {
                assertSame(chunk, table.chunk(row), "a row has moved while others work with it");
                table.inhabited(chunk);
            }
        });
        hammer.go();
        table.catchUp();
        assertEquals(there.size(), table.size());
        final Map<LevelChunk, Integer> rows = new IdentityHashMap<>();
        for (int row = 0; row < table.size(); ++row) {
            final LevelChunk chunk = table.chunk(row);
            assertTrue(there.contains(chunk));
            assertEquals(row, chunk.weft$row);
            assertEquals(chunk.locX, table.chunkX(row));
            assertEquals(chunk.locZ, table.chunkZ(row));
            assertEquals(null, rows.put(chunk, row));
            final double risk = ((double[])get(table, "blockRisk"))[row];
            assertTrue(risk == TickTable.UNKNOWN || risk == chunk.weft$randomTickHazard, "the number of another chunk");
        }
        for (final LevelChunk chunk : all) {
            assertEquals(there.contains(chunk), chunk.weft$row >= 0);
        }
    }

    private static Object get(final TickTable table, final String field) {
        try {
            return Unsafely.get(TickTable.class, field, table);
        } catch (final NoSuchFieldException e) {
            throw new AssertionError(e);
        }
    }

    private static LevelChunk chunk(final ServerLevel level, final int x, final int z) throws ReflectiveOperationException {
        final LevelChunk chunk = Unsafely.allocate(LevelChunk.class);
        Unsafely.set(net.minecraft.world.level.chunk.ChunkAccess.class, "locX", chunk, x);
        Unsafely.set(net.minecraft.world.level.chunk.ChunkAccess.class, "locZ", chunk, z);
        Unsafely.set(LevelChunk.class, "weft$row", chunk, -1);
        Unsafely.set(LevelChunk.class, "level", chunk, level);
        Unsafely.set(net.minecraft.world.level.chunk.ChunkAccess.class, "sections", chunk, new LevelChunkSection[0]);
        return chunk;
    }

    // ---- scores, maps, small tables

    @Test
    void teamsAndTheirPlayers() {
        final Scoreboard scoreboard = new Scoreboard();
        final Hammer hammer = new Hammer("teams");
        for (int i = 0; i < Hammer.WRITERS; ++i) {
            final PlayerTeam first = scoreboard.addPlayerTeam("first" + i);
            final PlayerTeam second = scoreboard.addPlayerTeam("second" + i);
            for (int j = 0; j < 50; ++j) {
                scoreboard.addPlayerToTeam("stays" + i + "-" + j, first);
            }
            final int writer = i;
            hammer.writer(random -> scoreboard.addPlayerToTeam("moves" + writer + "-" + random.nextInt(50), random.nextBoolean() ? first : second));
        }
        hammer.readers(random -> {
            final int writer = random.nextInt(Hammer.WRITERS);
            final PlayerTeam first = scoreboard.getPlayerTeam("first" + writer);
            assertSame(first, scoreboard.getPlayersTeam("stays" + writer + "-" + random.nextInt(50)));
            final PlayerTeam other = scoreboard.getPlayersTeam("moves" + writer + "-" + random.nextInt(50));
            assertTrue(other == null || other == first || other == scoreboard.getPlayerTeam("second" + writer));
            if (random.nextInt(50) == 0) {
                int stays = 0;
                for (final String player : first.getPlayers()) {
                    stays += player.startsWith("stays") ? 1 : 0;
                }
                assertEquals(50, stays);
            }
        });
        hammer.go();
        for (final PlayerTeam team : scoreboard.getPlayerTeams()) {
            for (final String player : team.getPlayers()) {
                assertSame(team, scoreboard.getPlayersTeam(player));
            }
        }
    }

    /** Mobs of all areas count, and lose their scores when they die. */
    @Test
    void noScoreIsLost() {
        final Scoreboard scoreboard = new Scoreboard();
        final ObjectiveCriteria criterion = ObjectiveCriteria.DUMMY;
        final Objective objective = scoreboard.addObjective("counts", criterion, Component.literal("counts"), ObjectiveCriteria.RenderType.INTEGER, false, null);
        final int names = 40;
        final int[][] counted = new int[Hammer.WRITERS][names];
        final Hammer hammer = new Hammer("scores");
        for (int i = 0; i < Hammer.WRITERS; ++i) {
            final int writer = i;
            hammer.writer(random -> {
                final int number = random.nextInt(names);
                final ScoreHolder holder = ScoreHolder.forNameOnly(writer + "-" + number);
                if (random.nextInt(20) == 0) {
                    scoreboard.resetAllPlayerScores(holder);
                    counted[writer][number] = 0;
                } else {
                    scoreboard.forAllObjectives(criterion, holder, score -> score.add(1));
                    ++counted[writer][number];
                }
            });
        }
        hammer.readers(random -> {
            for (final PlayerScoreEntry entry : scoreboard.listPlayerScores(objective)) {
                assertTrue(entry.value() >= 0);
            }
            assertTrue(scoreboard.getTrackedPlayers().size() <= names * Hammer.WRITERS);
            scoreboard.getPlayerScoreInfo(ScoreHolder.forNameOnly(random.nextInt(Hammer.WRITERS) + "-" + random.nextInt(names)), objective);
        });
        hammer.go();
        for (int i = 0; i < Hammer.WRITERS; ++i) {
            for (int number = 0; number < names; ++number) {
                final var score = scoreboard.getPlayerScoreInfo(ScoreHolder.forNameOnly(i + "-" + number), objective);
                assertEquals(counted[i][number], score == null ? 0 : score.value());
            }
        }
    }

    /** Writers in two areas draw on the same map. */
    @Test
    void everyColorOfAMapStays() {
        final MapItemSavedData map = MapItemSavedData.createForClient((byte)0, false, Level.OVERWORLD);
        final byte[][] last = new byte[Hammer.WRITERS][128 * 128 / Hammer.WRITERS];
        final Hammer hammer = new Hammer("maps");
        for (int i = 0; i < Hammer.WRITERS; ++i) {
            final int writer = i;
            hammer.writer(random -> {
                final int place = random.nextInt(last[writer].length);
                final byte color = (byte)random.nextInt(100);
                final int index = place * Hammer.WRITERS + writer;
                map.updateColor(index & 127, index >> 7, color);
                last[writer][place] = color;
            });
        }
        hammer.go();
        for (int i = 0; i < Hammer.WRITERS; ++i) {
            for (int place = 0; place < last[i].length; ++place) {
                assertEquals(last[i][place], map.colors[place * Hammer.WRITERS + i]);
            }
        }
    }

    /** {@code ChunkMap.entityMap}: some stay, others come and go, and the map grows and shrinks. */
    @Test
    void trackersComeAndGo() {
        final SharedIntMap<Integer> map = new SharedIntMap<>();
        for (int i = 0; i < 50; ++i) {
            map.put(1000 * i, (Integer)(1000 * i));
        }
        final Hammer hammer = new Hammer("trackers");
        for (int i = 0; i < Hammer.WRITERS; ++i) {
            final int writer = i;
            final Set<Integer> own = new HashSet<>();
            hammer.writer(random -> {
                final int key = 1 + writer + 10 * random.nextInt(random.nextBoolean() ? 3000 : 20);
                if (key % 1000 == 0) {
                    return;
                }
                if (own.size() > 1500) {
                    own.forEach(each -> assertEquals(each, map.remove((int)each)));
                    own.clear();
                } else if (own.add(key)) {
                    assertEquals(null, map.put(key, (Integer)key));
                } else {
                    own.remove(key);
                    assertEquals(key, map.remove(key));
                }
            });
        }
        hammer.readers(random -> {
            final int key = 1000 * random.nextInt(50);
            assertEquals(key, map.get(key));
            assertTrue(map.containsKey(key));
            final int other = random.nextInt(30000);
            final Integer found = map.get(other);
            assertTrue(found == null || found == other);
            if (random.nextInt(64) == 0) {
                int stay = 0;
                for (final Integer value : map.values()) {
                    stay += value % 1000 == 0 ? 1 : 0;
                }
                assertEquals(50, stay);
            }
        });
        hammer.go();
    }

    @Test
    void sharedMapsAndVersions() {
        final Object[] keys = new Object[4096];
        for (int i = 0; i < keys.length; ++i) {
            keys[i] = new Object();
        }
        final Object[] tables = {new SharedMap<Object, Object>()};
        final VarHandle handle = MethodHandles.arrayElementVarHandle(Object[].class);
        final int[] size = {0};
        final Version version = new Version();
        final int[] numbers = new int[64];
        final Hammer hammer = new Hammer("shared maps and versions");
        hammer.writer(random -> {
            @SuppressWarnings("unchecked") final SharedMap<Object, Object> table = (SharedMap<Object, Object>)tables[0];
            if (size[0] < keys.length) {
                table.put(keys[size[0]], size[0]);
                ++size[0];
            } else {
                size[0] = 0;
                handle.setRelease(tables, 0, new SharedMap<>());
            }
            version.begin();
            for (int i = 0; i < numbers.length; ++i) {
                ++numbers[i];
            }
            version.end();
        });
        hammer.readers(random -> {
            @SuppressWarnings("unchecked") final SharedMap<Object, Object> table = (SharedMap<Object, Object>)handle.getAcquire(tables, 0);
            final int key = random.nextInt(keys.length);
            final Object later = table.get(keys[key]);
            assertTrue(later == null || (Integer)later == key);
            if (later != null && key > 0) {
                assertEquals(key - 1, table.get(keys[key - 1]), "they were added in this order");
            }
            final int before = version.before();
            final int first = numbers[0];
            boolean same = true;
            for (final int number : numbers) {
                same &= number == first;
            }
            if (version.still(before)) {
                assertTrue(same, "half of a change");
            }
        });
        hammer.go();
    }

    /** A random source that two areas draw from does not give the same number twice and does not lose one. */
    @Test
    void randomSequencesLoseNothing() {
        final RandomSource plain = new net.minecraft.world.level.levelgen.XoroshiroRandomSource(5L);
        final RandomSource locked = new LockedRandom(new net.minecraft.world.level.levelgen.XoroshiroRandomSource(5L), new Object());
        final List<List<Long>> drawn = new ArrayList<>();
        final Hammer hammer = new Hammer("random sequences");
        for (int i = 0; i < Hammer.WRITERS; ++i) {
            final List<Long> own = new ArrayList<>();
            drawn.add(own);
            hammer.writer(random -> {
                if (own.size() < 100_000) {
                    own.add(locked.nextLong());
                }
            });
        }
        hammer.go();
        final Set<Long> all = drawn.stream().flatMap(List::stream).collect(Collectors.toSet());
        assertEquals(drawn.stream().mapToInt(List::size).sum(), all.size());
        for (int i = all.size(); i > 0; --i) {
            assertTrue(all.remove(plain.nextLong()));
        }
    }
}
