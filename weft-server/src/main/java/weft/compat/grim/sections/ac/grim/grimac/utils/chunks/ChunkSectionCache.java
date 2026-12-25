package weft.compat.grim.sections.ac.grim.grimac.utils.chunks;

import weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.chunk.impl.v_1_18.Chunk_v1_18;
import weft.compat.ClassTemplate.Replace;

/** Where GrimAC asks before it changes a block of a section. */
public final class ChunkSectionCache {

    @Replace
    public static BaseChunk detachSectionForWrite(final Column column, final int index, final BaseChunk section) {
        if (!(section instanceof final Chunk_v1_18 land) || !land.weft$isShared()) {
            return weft$detachSectionForWrite(column, index, section);
        }
        BaseChunk own = land.weft$own();
        if (own == null) {
            own = copySection(section);
        }
        final long[] keys = column.sectionKeys();
        if (keys[index] != 0L) { // GrimAC's own sharing is on as well
            release(keys[index], section);
            keys[index] = 0L;
        }
        column.chunks()[index] = own;
        return own;
    }

    private static native BaseChunk weft$detachSectionForWrite(Column column, int index, BaseChunk section);

    public static native BaseChunk copySection(BaseChunk section);

    public static native void release(long key, BaseChunk section);
}
