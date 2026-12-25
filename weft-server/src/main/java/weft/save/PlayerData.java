package weft.save;

import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.io.FastByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.zip.GZIPOutputStream;
import net.minecraft.Util;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.entity.player.Player;

/**
 * The {@code .dat} file of a player as bytes that only have to be compressed. Not the tag itself: parts of it can belong to items that go on living, and plugins change such parts.
 */
public record PlayerData(Path folder, String uuid, String name, byte[] bytes, int length) implements PlayerFiles.Write {

    /** On the thread that may read the player. */
    public static PlayerFiles.Write of(final Path folder, final Player player) throws IOException {
        final CompoundTag tag = player.saveWithoutId(new CompoundTag());
        final FastByteArrayOutputStream bytes = new FastByteArrayOutputStream(1 << 14);
        NbtIo.write(tag, new DataOutputStream(bytes));
        return PlayerFiles.checked(new PlayerData(folder, player.getStringUUID(), player.getScoreboardName(), bytes.array, bytes.length), "data", out -> NbtIo.writeCompressed(tag, out));
    }

    @Override
    public Path path() {
        return this.folder.resolve(this.uuid + ".dat");
    }

    /** The second half of {@code PlayerDataStorage.save}. */
    @Override
    public void write() {
        try {
            final FastByteArrayOutputStream compressed = new FastByteArrayOutputStream(1 << 13);
            try (GZIPOutputStream out = new GZIPOutputStream(compressed)) {
                out.write(this.bytes, 0, this.length);
            }
            if (DiskConfirm.isOn()) {
                this.replace(compressed);
                return;
            }
            final Path latest = Files.createTempFile(this.folder, this.uuid + "-", ".dat");
            // like NbtIo, but in one piece: with SYNC the disk has to confirm every single one
            try (var out = Files.newOutputStream(latest, StandardOpenOption.SYNC, StandardOpenOption.WRITE, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
                out.write(compressed.array, 0, compressed.length);
            }
            Util.safeReplaceFile(this.path(), latest, this.folder.resolve(this.uuid + ".dat_old"));
        } catch (final Exception e) {
            LogUtils.getLogger().warn("Failed to save player data for {}", this.name, e);
        }
    }

    /** The same, but the disk confirms the file after it has got its name. */
    private void replace(final FastByteArrayOutputStream compressed) throws IOException {
        final Path path = this.path();
        final boolean confirmed = DiskConfirm.settle(path);
        final Path latest = Files.createTempFile(this.folder, this.uuid + "-", ".dat");
        final FileChannel file = DiskConfirm.write(latest, compressed.array, compressed.length);
        boolean isThere = false;
        try {
            if (confirmed) {
                Util.safeReplaceFile(path, latest, this.folder.resolve(this.uuid + ".dat_old"));
            } else {
                Files.move(latest, path, StandardCopyOption.REPLACE_EXISTING);
            }
            isThere = true;
        } finally {
            if (isThere) {
                DiskConfirm.later(path, this.name, file);
            } else { // what the disk says about this one says nothing about the file that still has the name
                file.close();
            }
        }
    }
}
