package weft.world;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.common.util.MoonriseConstants;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * How far the chunks around a player have come, in a square around him instead of a hash table: before a chunk is sent or ticks, the loader asks for the 8 or 24 around it, which are beside it here.
 *
 * <p>A chunk's place depends only on its coordinates, so nothing has to be moved when the player walks. All chunks that are in here at the same time are in one square of at most 69 chunks, because the
 * loader takes out those that he has left before it puts in new ones. So no two of them have the same place. The map that this one extends stays empty, unless the two are compared.</p>
 */
public final class LoaderStages extends Long2ByteOpenHashMap {

    private static final Switch SWITCH = Switch.of("chunkloader.stages", true);
    private static final int SHIFT = 7;
    private static final int MASK = (1 << SHIFT) - 1;

    /** False if somebody has raised Paper's limit for the view distance. */
    static final boolean FITS = 2 * (MoonriseConstants.MAX_VIEW_DISTANCE + 2) + 1 <= MASK;

    private static final boolean BOTH = Weft.VERIFY || SWITCH.tested();

    private final byte[] stages = new byte[1 << 2 * SHIFT];

    private LoaderStages() {
        super(1);
    }

    public static Long2ByteOpenHashMap create() {
        return SWITCH.enabled() && FITS ? new LoaderStages() : new Long2ByteOpenHashMap();
    }

    private static int place(final long chunk) {
        return (CoordinateUtils.getChunkZ(chunk) & MASK) << SHIFT | CoordinateUtils.getChunkX(chunk) & MASK;
    }

    @Override
    public byte get(final long chunk) {
        if (!SWITCH.on()) {
            return super.get(chunk);
        }
        final byte stage = this.stages[place(chunk)];
        if (Weft.VERIFY) {
            Verify.check("chunkloader.stages", stage == super.get(chunk), () -> "chunk " + CoordinateUtils.getChunkX(chunk) + " " + CoordinateUtils.getChunkZ(chunk) + " at stage " + stage + ", not " + super.get(chunk));
        }
        return stage;
    }

    @Override
    public byte put(final long chunk, final byte stage) {
        final byte before = this.get(chunk);
        this.stages[place(chunk)] = stage;
        if (BOTH) {
            super.put(chunk, stage);
        }
        return before;
    }

    @Override
    public byte remove(final long chunk) {
        final byte before = this.get(chunk);
        this.stages[place(chunk)] = 0;
        if (BOTH) {
            super.remove(chunk);
        }
        return before;
    }

    @Override
    public boolean replace(final long chunk, final byte from, final byte to) {
        if (this.get(chunk) != from) {
            return false;
        }
        this.put(chunk, to);
        return true;
    }
}
