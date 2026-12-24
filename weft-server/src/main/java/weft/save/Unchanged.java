package weft.save;

import ca.spottedleaf.moonrise.patches.starlight.light.SWMRNibbleArray;
import it.unimi.dsi.fastutil.shorts.ShortList;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.storage.ChunkStorage;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.jspecify.annotations.Nullable;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * Chunks that hold what their file holds are not written. Reading a chunk uses the same setters as making one, so in Paper each chunk counts as changed from the
 * moment it is loaded, and all the land that players only fly over is packed and written again when they have passed.
 *
 * <p>A chunk is trusted to say itself when it changes, as in Paper after its first save, but only if nothing in it is known to change silently: chunks with block
 * entities, starts of structures or work left over from generation are written as before. The time players have spent near it and its light are compared, and its
 * sections know whether anybody has written into them: ore of new land beside it, /place and plugins do that without a word to the chunk.</p>
 */
public final class Unchanged {

    private static final Switch SWITCH = Switch.of("unchanged", true);
    /** For {@link LevelChunk#weft$timeInFile}: only the chunk's own flag counts, as in Paper. */
    public static final long ASK_FLAG = Long.MIN_VALUE;
    private static volatile boolean diskFailed;
    private static final @Nullable Map<LevelChunk, CompoundTag> FILES = Weft.VERIFY ? Collections.synchronizedMap(new WeakHashMap<>()) : null;

    private Unchanged() {
    }

    /** Before the converters, which may write into the data. */
    public static boolean isOfThisVersion(final CompoundTag file) {
        return SWITCH.enabled() && ChunkStorage.getVersion(file) == net.minecraft.SharedConstants.getCurrentVersion().getDataVersion().getVersion();
    }

    /** By the thread that has read the chunk, before anybody else knows it. */
    public static void loaded(final ProtoChunk read, final SerializableChunkData data, final @Nullable CompoundTag file) {
        if (!(read instanceof final ImposterProtoChunk imposter)) {
            return;
        }
        final LevelChunk chunk = imposter.getWrapped();
        if (!chunk.isLightCorrect() || !data.chunkPos().equals(chunk.getPos()) || !data.upgradeData().isEmpty() || data.belowZeroRetrogen() != null
            || !data.entities().isEmpty() || !data.blockEntities().isEmpty() || data.heightmaps().size() != ChunkStatus.FULL.heightmapsAfter().size()) {
            return;
        }
        for (final ShortList left : data.postProcessingSections()) {
            if (left != null && !left.isEmpty()) {
                return;
            }
        }
        for (final StructureStart start : chunk.getAllStarts().values()) {
            if (start.isValid()) {
                return; // counts how often a map has found it, and its pieces remember what they have placed
            }
        }
        for (final LevelChunkSection section : chunk.getSections()) {
            section.weft$markAsRead();
        }
        chunk.tryMarkSaved();
        chunk.weft$timeInFile = data.inhabitedTime();
        if (FILES != null && file != null) {
            FILES.put(chunk, file);
        }
    }

    /** A copy for {@link #loaded} to compare with, only with -Dweft.verify=true. */
    public static @Nullable CompoundTag forVerify(final CompoundTag file) {
        return FILES == null ? null : file.copy();
    }

    /** Whether the chunk need not be written. Paper would write it now, so from here on its flag decides as it does there. */
    public static boolean isSaved(final ChunkAccess chunk) {
        if (chunk.isUnsaved()) {
            return false;
        }
        // a loaded chunk that only generation has seen says that it is saved, and cannot be written at all: what its neighbours did to its light goes with it, as in Paper
        if (chunk instanceof final LevelChunk level && level.weft$timeInFile != ASK_FLAG) {
            if (diskFailed || level.weft$timeInFile != level.getInhabitedTime() || level.weft$hasBlockEntities() || written(level.getSections())
                || changed(level.starlight$getBlockNibbles()) || changed(level.starlight$getSkyNibbles())) {
                level.markUnsaved();
                return false;
            }
            level.weft$timeInFile = ASK_FLAG;
            verify(level);
        }
        return true;
    }

    /** The chunk goes to the file now. */
    public static void written(final ChunkAccess chunk) {
        if (chunk instanceof final LevelChunk level) {
            level.weft$timeInFile = ASK_FLAG;
        }
    }

    /**
     * The disk did not take a chunk. Its data waits in memory and is what the next one who loads the chunk gets, so from now on "as it was loaded" is not "as in the file":
     * loaded chunks count as changed, as in Paper, and are written when the disk is well again.
     */
    public static void writeFailed() {
        diskFailed = true;
    }

    private static boolean written(final LevelChunkSection[] sections) {
        for (final LevelChunkSection section : sections) {
            if (!section.weft$isAsRead()) {
                return true;
            }
        }
        return false;
    }

    private static boolean changed(final SWMRNibbleArray[] light) {
        for (final SWMRNibbleArray section : light) {
            if (section.weft$version != 0) {
                return true;
            }
        }
        return false;
    }

    private static void verify(final LevelChunk chunk) {
        final CompoundTag file = FILES == null ? null : FILES.remove(chunk);
        if (file != null) {
            final CompoundTag now = SerializableChunkData.weft$copyOf(chunk.level, chunk, false).write();
            for (final CompoundTag tag : new CompoundTag[] {file, now}) {
                tag.remove("LastUpdate");
                final CompoundTag references = tag.getCompound("structures").getCompound("References"); // sets, written in the order in which they happen to be in memory
                references.getAllKeys().forEach(key -> java.util.Arrays.sort(references.getLongArray(key)));
            }
            Verify.check("unchanged chunks", now.equals(file), () -> chunk.getPos() + ": " + now.getAllKeys().stream().filter(key -> !now.get(key).equals(file.get(key))).toList());
        }
    }
}
