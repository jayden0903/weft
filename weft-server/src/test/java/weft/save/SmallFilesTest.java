package weft.save;

import ca.spottedleaf.concurrentutil.executor.queue.PrioritisedTaskQueue;
import ca.spottedleaf.concurrentutil.util.Priority;
import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO.RegionDataController;
import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO.RegionDataController.ReadData.ReadResult;
import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO.RegionFileType;
import ca.spottedleaf.moonrise.patches.chunk_system.level.ChunkSystemServerLevel;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** What the reader of the files hands on of the entities of a chunk, whether somebody waits for them or not. */
class SmallFilesTest {

    @BeforeAll
    static void start() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static CompoundTag tag() {
        final CompoundTag tag = new CompoundTag();
        tag.putInt("entities", 3);
        return tag;
    }

    /** A file with one answer for every chunk. */
    private static final class OneAnswer extends RegionDataController {

        private final ReadData answer;

        private OneAnswer(final PrioritisedTaskQueue reader, final PrioritisedTaskQueue workers, final ReadData answer) {
            super(RegionFileType.ENTITY_DATA, reader, workers);
            this.answer = answer;
        }

        @Override
        public RegionFileStorage getCache() {
            return null;
        }

        @Override
        public WriteData startWrite(final int chunkX, final int chunkZ, final CompoundTag compound) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void finishWrite(final int chunkX, final int chunkZ, final WriteData writeData) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ReadData readData(final int chunkX, final int chunkZ) {
            return this.answer;
        }

        @Override
        public CompoundTag finishRead(final int chunkX, final int chunkZ, final ReadData readData) {
            return tag();
        }
    }

    /** @param left whether something is left for the threads that load */
    private static void handsOn(final ReadResult result, final CompoundTag inOwnFile, final CompoundTag expected, final Priority priority, final boolean left) {
        final PrioritisedTaskQueue reader = new PrioritisedTaskQueue();
        final PrioritisedTaskQueue workers = new PrioritisedTaskQueue();
        final OneAnswer file = new OneAnswer(reader, workers, new RegionDataController.ReadData(result, null, inOwnFile));
        final ServerLevel level = Mockito.mock(ServerLevel.class);
        Mockito.when(((ChunkSystemServerLevel)level).moonrise$getEntityChunkDataController()).thenReturn(file);
        final List<CompoundTag> got = new ArrayList<>();
        MoonriseRegionFileIO.loadDataAsync(level, 5, 7, RegionFileType.ENTITY_DATA, (tag, thrown) -> {
            assertEquals(null, thrown);
            got.add(tag);
        }, false, priority);
        while (reader.executeTask()) {
        }
        assertEquals(left ? 0 : 1, got.size());
        while (workers.executeTask()) {
        }
        assertEquals(1, got.size());
        assertEquals(expected, got.get(0));
        assertFalse(file.hasTasks());
    }

    @Test
    void nothingInTheFile() {
        handsOn(ReadResult.NO_DATA, null, null, Priority.NORMAL, false);
        handsOn(ReadResult.NO_DATA, null, null, Priority.BLOCKING, false);
    }

    @Test
    void aChunkInTheFile() {
        handsOn(ReadResult.HAS_DATA, null, tag(), Priority.NORMAL, true);
        handsOn(ReadResult.HAS_DATA, null, tag(), Priority.BLOCKING, false);
    }

    /** More than a megabyte. */
    @Test
    void aChunkWithAFileOfItsOwn() {
        handsOn(ReadResult.SYNC_READ, tag(), tag(), Priority.NORMAL, false);
        handsOn(ReadResult.SYNC_READ, tag(), tag(), Priority.BLOCKING, false);
    }
}
