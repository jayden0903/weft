package weft.world;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import javax.annotation.Nullable;
import net.minecraft.world.level.chunk.LevelChunk;
import weft.Switch;

/**
 * A direct-mapped cache in front of the hash table of full chunks. Two chunks that are 256 apart share a slot; the one
 * that lost it is found in the table, so {@code null} only means "ask the table".
 *
 * <p>Only the main thread writes, at the one place where the table is written. A slot never holds a chunk that is not in the
 * table: {@link #put} comes after the table's put, {@link #remove} before its remove. Any thread may read, with the
 * same result as reading the table at about the same time.</p>
 */
public final class ChunkGrid {

    public static final Switch SWITCH = Switch.of("chunkcache", true);

    private static final VarHandle SLOT = MethodHandles.arrayElementVarHandle(LevelChunk[].class);
    private static final int BITS = 8;
    private static final int MASK = (1 << BITS) - 1;

    /** For a level without chunks, some servers have many of them. Nobody writes to it. */
    private static final LevelChunk[] EMPTY = new LevelChunk[1 << (2 * BITS)];

    private LevelChunk[] slots = EMPTY; // not volatile: a thread that sees the one before finds nothing in it and asks the table
    private int used; // slots that hold a chunk

    private static int slot(final int chunkX, final int chunkZ) {
        return (chunkZ & MASK) << BITS | (chunkX & MASK);
    }

    @Nullable
    public LevelChunk get(final int chunkX, final int chunkZ) {
        final LevelChunk chunk = (LevelChunk)SLOT.getAcquire(this.slots, slot(chunkX, chunkZ));
        return chunk != null && chunk.locX == chunkX && chunk.locZ == chunkZ ? chunk : null;
    }

    public void put(final int chunkX, final int chunkZ, final LevelChunk chunk) {
        if (this.slots == EMPTY) {
            this.slots = new LevelChunk[EMPTY.length];
        }
        final int slot = slot(chunkX, chunkZ);
        if (this.slots[slot] == null) {
            ++this.used;
        }
        SLOT.setRelease(this.slots, slot, chunk);
    }

    public void remove(final int chunkX, final int chunkZ) {
        if (this.get(chunkX, chunkZ) != null) {
            SLOT.setRelease(this.slots, slot(chunkX, chunkZ), null);
            if (--this.used == 0) {
                this.slots = EMPTY;
            }
        }
    }
}
