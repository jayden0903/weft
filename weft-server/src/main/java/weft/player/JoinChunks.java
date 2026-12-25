package weft.player;

import ca.spottedleaf.concurrentutil.util.Priority;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkTaskScheduler;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.Util;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Mth;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.storage.PlayerDataStorage;
import org.jspecify.annotations.Nullable;
import weft.Switch;
import weft.save.PlayerFiles;

/**
 * The first tick of a player reads the blocks where he stands, and in Paper the server thread waits until that chunk has come from the disk, behind all others that are just being loaded: up to 180 ms.
 * The chunks around the place where he left are loaded while his client still goes through the configuration phase, and the one where he really is placed gets the highest priority at once.
 *
 * <p>Plugins see nothing of it: the chunks stay one step before the one in which they become part of the world ({@code ChunkLoadEvent}), and that step comes when Paper would do it. Land that is not there
 * yet is not made. If players mostly come out somewhere else, for example because a plugin sends everybody to the lobby, only a few are tried.</p>
 *
 * <p>Main thread, except for reading the file.</p>
 */
public final class JoinChunks {

    private static final Switch SWITCH = Switch.of("join.chunks", true);

    private static final TicketType<UUID> TICKET = TicketType.create("weft:join", UUID::compareTo, 20 * 20);
    private static final ChunkStatus BEFORE_FULL = ChunkStatus.SPAWN;
    private static final int RADIUS = 1;
    /** As many more players that came out somewhere else than in the right place. */
    private static final int MOST_WRONG = 8;
    private static final int TRY_ONE_OF = 16;

    private record Place(@Nullable UUID world, @Nullable String dimension, int chunkX, int chunkZ) {
    }

    /** With the id of the world, not the world itself: it may be unloaded before the player comes, and who leaves during the configuration phase stays here for a while. */
    private record Expected(UUID world, int chunkX, int chunkZ) {
    }

    private static final Map<UUID, Expected> EXPECTED = new HashMap<>();
    private static int wrong;
    private static int left;

    private JoinChunks() {
    }

    /** The player has logged in and the configuration phase begins. */
    public static void expect(final MinecraftServer server, final UUID player) {
        final PlayerDataStorage storage = server.playerDataStorage;
        if (!SWITCH.on() || storage == null || storage.getClass() != PlayerDataStorage.class || wrong >= MOST_WRONG && ++left % TRY_ONE_OF != 0) {
            return;
        }
        final Path file = storage.weft$file(player);
        Util.ioPool().execute(() -> {
            final Place place = read(file);
            if (place != null) {
                server.execute(() -> load(server, player, place));
            }
        });
    }

    private static @Nullable Place read(final Path file) {
        try {
            PlayerFiles.await(file);
            if (!Files.isRegularFile(file)) {
                return null;
            }
            final CompoundTag tag;
            try (var in = new BufferedInputStream(Files.newInputStream(file))) {
                tag = NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap());
            }
            final ListTag pos = tag.getList("Pos", Tag.TAG_DOUBLE);
            if (pos.size() != 3) {
                return null;
            }
            return new Place(
                tag.contains("WorldUUIDMost") && tag.contains("WorldUUIDLeast") ? new UUID(tag.getLong("WorldUUIDMost"), tag.getLong("WorldUUIDLeast")) : null,
                tag.contains("Dimension", Tag.TAG_STRING) ? tag.getString("Dimension") : null,
                Mth.floor(pos.getDouble(0)) >> 4, Mth.floor(pos.getDouble(2)) >> 4
            );
        } catch (final IOException | RuntimeException e) {
            return null; // the server reads it again when he is placed, and reports it
        }
    }

    private static void load(final MinecraftServer server, final UUID player, final Place place) {
        final ServerLevel level = level(server, place);
        if (level == null || server.getPlayerList().getPlayer(player) != null) {
            return;
        }
        if (EXPECTED.size() > 1000) {
            EXPECTED.clear(); // those who left before they were placed
        }
        EXPECTED.put(player, new Expected(level.uuid, place.chunkX, place.chunkZ));
        final ChunkTaskScheduler scheduler = level.moonrise$getChunkTaskScheduler();
        final int ticketLevel = ChunkTaskScheduler.getTicketLevel(BEFORE_FULL);
        for (int x = place.chunkX - RADIUS; x <= place.chunkX + RADIUS; ++x) {
            for (int z = place.chunkZ - RADIUS; z <= place.chunkZ + RADIUS; ++z) {
                if (level.weft$chunk(x, z) != null) {
                    continue;
                }
                final int chunkX = x;
                final int chunkZ = z;
                scheduler.scheduleChunkLoad(chunkX, chunkZ, ChunkStatus.EMPTY, true, Priority.HIGH, chunk -> {
                    if (chunk == null || chunk.getPersistedStatus() != ChunkStatus.FULL) {
                        return;
                    }
                    scheduler.chunkHolderManager.addTicketAtLevel(TICKET, CoordinateUtils.getChunkKey(chunkX, chunkZ), ticketLevel, player);
                    scheduler.scheduleChunkLoad(chunkX, chunkZ, BEFORE_FULL, true, Priority.HIGH, null);
                });
            }
        }
    }

    private static @Nullable ServerLevel level(final MinecraftServer server, final Place place) {
        for (final ServerLevel level : server.getAllLevels()) {
            if (place.world != null && place.world.equals(level.uuid)) {
                return level;
            }
        }
        if (place.world != null || place.dimension == null) {
            return null;
        }
        final ResourceLocation name = ResourceLocation.tryParse(place.dimension);
        return name == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, name));
    }

    /** It is certain now where he comes out, after {@code PlayerSpawnLocationEvent}. */
    public static void placed(final UUID player, final ServerLevel level, final double x, final double z) {
        final int chunkX = Mth.floor(x) >> 4;
        final int chunkZ = Mth.floor(z) >> 4;
        final Expected expected = EXPECTED.remove(player);
        if (expected != null) {
            final boolean right = expected.world.equals(level.uuid) && Math.abs(expected.chunkX - chunkX) <= RADIUS && Math.abs(expected.chunkZ - chunkZ) <= RADIUS;
            wrong = right ? Math.max(0, wrong - 1) : Math.min(MOST_WRONG, wrong + 1);
        }
        if (SWITCH.on() && level.weft$chunk(chunkX, chunkZ) == null) {
            level.moonrise$getChunkTaskScheduler().scheduleChunkLoad(chunkX, chunkZ, BEFORE_FULL, true, Priority.HIGHEST, null);
        }
    }
}
