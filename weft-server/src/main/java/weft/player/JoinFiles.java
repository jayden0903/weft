package weft.player;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.Util;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import weft.Switch;
import weft.save.PlayerFiles;

/**
 * The server thread reads the statistics and advancements of a player when he joins, and stands still until the disk has them: a quarter of a second while the disk is busy with the land of others, or
 * while a virus scanner looks at the file for the first time. Here another thread reads both when his configuration phase begins, and throws away what it has read: then the system has them in its memory. The
 * server thread reads the files as before, so nothing can be out of date. {@link JoinChunks} does the same for the third file.
 */
public final class JoinFiles {

    private static final Switch SWITCH = Switch.of("join.files", true);

    private JoinFiles() {
    }

    /** The player has logged in and the configuration phase begins. */
    public static void expect(final MinecraftServer server, final UUID player) {
        if (!SWITCH.on() || server.playerDataStorage == null) { // a server that has no folder, in tests
            return;
        }
        final Path statistics = server.getWorldPath(LevelResource.PLAYER_STATS_DIR).resolve(player + ".json");
        final Path advancements = server.getWorldPath(LevelResource.PLAYER_ADVANCEMENTS_DIR).resolve(player + ".json");
        Util.ioPool().execute(() -> {
            read(advancements);
            read(statistics);
        });
    }

    /** @return how many bytes there are */
    static long read(final Path file) {
        PlayerFiles.await(file);
        if (!Files.isRegularFile(file)) {
            return 0L;
        }
        long size = 0L;
        try (InputStream in = Files.newInputStream(file)) {
            final byte[] buffer = new byte[1 << 14];
            for (int count; (count = in.read(buffer)) > 0; ) {
                size += count;
            }
        } catch (final IOException | RuntimeException e) {
            // the server thread reads it again and reports it
        }
        return size;
    }
}
