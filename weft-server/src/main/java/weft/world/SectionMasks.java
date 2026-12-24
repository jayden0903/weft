package weft.world;

import net.minecraft.util.BitStorage;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.SingleValuePalette;
import weft.ai.StateFacts;

/**
 * {@link CellMasks} of one block storage that are kept up to date. An object of its own, because most containers never have one: nobody asks for the masks of biomes, and
 * those of a container with a single block follow from that block.
 *
 * <p>Written by whoever may write to the storage. Other threads can read them, but see a write that runs at the same time late.</p>
 */
public final class SectionMasks {

    private long fluidCells;
    private long solidQuarts;
    /** The state generation of the masks plus the number of stale writes until the next scan. Written last and read first. */
    private volatile int until;

    private SectionMasks(final long fluidCells, final long solidQuarts, final int until) {
        this.fluidCells = fluidCells;
        this.solidQuarts = solidQuarts;
        this.until = until;
    }

    /** Nobody may write to the storage meanwhile. */
    public static SectionMasks scan(final Palette<?> palette, final BitStorage storage) {
        final int generation = StateFacts.stateGeneration(); // before the states are read
        final CellMasks masks = CellMasks.scan(palette, storage);
        return new SectionMasks(masks.fluidCells(), masks.solidQuarts(), generation + CellMasks.MAX_STALE_WRITES);
    }

    /** Whether the masks follow from the palette, then there are none to keep. */
    public static boolean ofOneBlock(final Palette<?> palette) {
        return palette instanceof SingleValuePalette;
    }

    public static long fluidCells(final Palette<?> single) {
        return ((BlockState)single.valueFor(0)).getFluidState().isEmpty() ? 0L : ~0L;
    }

    public static long solidQuarts(final Palette<?> single) {
        return ((BlockState)single.valueFor(0)).weft$alwaysConductor ? ~0L : 0L;
    }

    public boolean valid() {
        final int writesLeft = this.until - StateFacts.stateGeneration();
        return writesLeft > 0 && writesLeft <= CellMasks.MAX_STALE_WRITES;
    }

    public long fluidCells() {
        return this.fluidCells;
    }

    public long solidQuarts() {
        return this.solidQuarts;
    }

    /** After the palette has an id for the state, because that can replace the data and with it this object. */
    public void beforeWrite(final int index, final BlockState block) {
        if (!this.valid()) {
            return;
        }
        final long cell = CellMasks.bit(index);
        boolean stale = false;
        if (!block.getFluidState().isEmpty()) {
            this.fluidCells |= cell;
        } else {
            stale = (this.fluidCells & cell) != 0L;
        }
        if (!block.weft$alwaysConductor) {
            this.solidQuarts &= ~cell;
        } else {
            stale |= (this.solidQuarts & cell) == 0L;
        }
        if (stale) {
            --this.until;
        }
    }

    /** For another storage with the same blocks. The two are written to separately from now on. */
    public SectionMasks copy() {
        final int until = this.until; // first
        return new SectionMasks(this.fluidCells, this.solidQuarts, until);
    }
}
