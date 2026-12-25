package weft.world;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * Whether a chunk was sent to a player, as a bit per chunk of a square around him, beside the loader's set of them. The tracker asks for it all the time.
 *
 * <p>As in {@link LoaderStages} a chunk's place depends only on its coordinates. All chunks that were sent are at most 33 away from the player's chunk, so whoever is less than 64 away from it is
 * the only one for his place. For the others the set is asked: while a player is moved far away, his old chunks are still in it.</p>
 */
public final class SentChunks {

    private static final Switch SWITCH = Switch.of("chunkloader.sent", true);
    private static final int SIDE = 128;

    private final long[] bits = new long[SIDE * (SIDE / Long.SIZE)];

    private static int word(final int x, final int z) {
        return (z & SIDE - 1) << 1 | x >> 6 & 1;
    }

    public void add(final int x, final int z) {
        this.bits[word(x, z)] |= 1L << x;
    }

    public void remove(final int x, final int z) {
        this.bits[word(x, z)] &= ~(1L << x);
    }

    /**
     * @param all the loader's set
     * @param centerX where the loader has the player
     */
    public boolean contains(final LongOpenHashSet all, final long chunk, final int x, final int z, final int centerX, final int centerZ) {
        if (!SWITCH.on() || !LoaderStages.FITS || Math.abs((long)x - centerX) >= SIDE / 2 || Math.abs((long)z - centerZ) >= SIDE / 2) {
            return all.contains(chunk);
        }
        final boolean sent = (this.bits[word(x, z)] & 1L << x) != 0L;
        if (Weft.VERIFY) {
            Verify.check("chunkloader.sent", sent == all.contains(chunk), () -> "chunk " + x + " " + z + " for a player at " + centerX + " " + centerZ + ": " + sent);
        }
        return sent;
    }
}
