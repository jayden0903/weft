package weft.save;

import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.io.FastByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.zip.GZIPOutputStream;
import net.minecraft.Util;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import weft.Switch;

/**
 * The {@code level.dat} of a world at an autosave, as bytes that only have to be compressed. Paper compresses it and waits until the disk has confirmed it, in the middle of a tick and once per world, while the
 * chunks of the same autosave are on their way to the same disk.
 *
 * <p>Only the autosave: {@code World.save}, {@code save-all} and the end of the server write it themselves, after what is still to come here ({@link PlayerFiles#await}).</p>
 */
public record LevelData(Path folder, Path path, Path old, byte[] bytes, int length) implements PlayerFiles.Write {

    private static final Switch SWITCH = Switch.of("saves.level", true);

    /** @return false if the caller has to do it the old way */
    public static boolean save(final Path folder, final Path path, final Path old, final CompoundTag tag) {
        if (!SWITCH.on()) {
            return false;
        }
        try {
            final FastByteArrayOutputStream bytes = new FastByteArrayOutputStream(1 << 14);
            NbtIo.write(tag, new DataOutputStream(bytes));
            PlayerFiles.give(PlayerFiles.checked(new LevelData(folder, path, old, bytes.array, bytes.length), "level", out -> NbtIo.writeCompressed(tag, out)));
            return true;
        } catch (final IOException e) {
            return false;
        }
    }

    @Override
    public void write() {
        try {
            final FastByteArrayOutputStream compressed = new FastByteArrayOutputStream(1 << 13);
            try (GZIPOutputStream out = new GZIPOutputStream(compressed)) {
                out.write(this.bytes, 0, this.length);
            }
            final Path latest = Files.createTempFile(this.folder, "level", ".dat");
            try (var out = Files.newOutputStream(latest, StandardOpenOption.SYNC, StandardOpenOption.WRITE, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
                out.write(compressed.array, 0, compressed.length);
            }
            Util.safeReplaceFile(this.path, latest, this.old);
        } catch (final Exception e) {
            LogUtils.getLogger().error("Failed to save level {}", this.folder, e);
        }
    }
}
