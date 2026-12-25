package weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.chunk.impl.v_1_18;

import weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.chunk.palette.DataPalette;
import weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.chunk.palette.GlobalPalette;
import weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.chunk.palette.ListPalette;
import weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.chunk.palette.MapPalette;
import weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.chunk.palette.Palette;
import weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.chunk.palette.SingletonPalette;
import weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.chunk.storage.BaseStorage;
import weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.chunk.storage.BitStorage;
import weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.player.ClientVersion;
import java.util.Arrays;
import weft.compat.ClassTemplate.Add;
import weft.compat.grim.Sections;

/** 16 x 16 x 16 blocks as the packet has them: a list of states, and for each block the place in the list. */
public class Chunk_v1_18 implements BaseChunk {

    private ClientVersion version;

    /** Several players may have it. Set before anybody else can see it, and never changed again; nor is anything else of this section. */
    @Add
    private boolean weft$shared;

    public Chunk_v1_18(final ClientVersion version, final int blockCount, final int fluidCount, final DataPalette chunkData, final DataPalette biomeData) {
    }

    @Override
    public native int getBlockId(int x, int y, int z);

    public native int getBlockCount();

    public native int getFluidCount();

    public native DataPalette getChunkData();

    public native DataPalette getBiomeData();

    @Add
    public boolean weft$isShared() {
        return this.weft$shared;
    }

    /** One that consists of the same, which another player may have already, or this one. */
    @Add
    public BaseChunk weft$common() {
        if (this.weft$shared || this.getBiomeData() != null) {
            return this;
        }
        final DataPalette data = this.getChunkData();
        final Palette palette = data.palette;
        if (!(palette instanceof SingletonPalette || palette instanceof ListPalette || palette instanceof MapPalette || palette == GlobalPalette.INSTANCE)
            || data.storage != null && !(data.storage instanceof BitStorage)) {
            return this;
        }
        this.weft$shared = true;
        final Object common = Sections.common(this.weft$sum(), this, Chunk_v1_18::weft$same);
        if (Sections.VERIFY) {
            this.weft$verify((Chunk_v1_18) common);
        }
        return (Chunk_v1_18) common;
    }

    @Add
    private long weft$sum() {
        final DataPalette data = this.getChunkData();
        final Palette palette = data.palette;
        long sum = this.getBlockCount() * 31L + this.getFluidCount();
        if (palette != GlobalPalette.INSTANCE) {
            final int size = palette.size();
            for (int i = 0; i < size; ++i) {
                sum = Sections.mix(sum, palette.idToState(i));
            }
        }
        final BaseStorage storage = data.storage;
        if (storage != null) {
            sum = Sections.mix(sum, storage.getBitsPerEntry());
            for (final long word : storage.getData()) {
                sum = Sections.mix(sum, word);
            }
        }
        return sum;
    }

    /** Whether they answer every question in the same way, also after the same changes. */
    @Add
    private static boolean weft$same(final Object one, final Object other) {
        final Chunk_v1_18 a = (Chunk_v1_18) one, b = (Chunk_v1_18) other;
        final DataPalette first = a.getChunkData(), second = b.getChunkData();
        final Palette p = first.palette, q = second.palette;
        if (a.getBlockCount() != b.getBlockCount() || a.getFluidCount() != b.getFluidCount() || first.paletteType != second.paletteType
            || p.getClass() != q.getClass() || p.getBits() != q.getBits() || p.size() != q.size()) {
            return false;
        }
        if (p != q) {
            final int size = p.size();
            for (int i = 0; i < size; ++i) {
                if (p.idToState(i) != q.idToState(i)) {
                    return false;
                }
            }
        }
        final BaseStorage s = first.storage, t = second.storage;
        return s == null || t == null ? s == t : s.getBitsPerEntry() == t.getBitsPerEntry() && Arrays.equals(s.getData(), t.getData());
    }

    /** One of its own that may be changed, with everything in the same place. Null if that cannot be had. */
    @Add
    public BaseChunk weft$own() {
        final DataPalette data = this.getChunkData();
        final Palette from = data.palette;
        final Palette palette;
        if (from instanceof ListPalette) {
            final int[] states = new int[from.size()];
            for (int i = 0; i < states.length; ++i) {
                states[i] = from.idToState(i);
            }
            palette = new ListPalette(from.getBits(), states);
        } else if (from instanceof MapPalette) {
            final int size = from.size();
            palette = new MapPalette(from.getBits());
            for (int i = 0; i < size; ++i) {
                if (palette.stateToId(from.idToState(i)) != i) {
                    return null; // the same state twice
                }
            }
        } else {
            palette = from; // these two never change
        }
        final BaseStorage storage = data.storage;
        final BaseStorage copy = storage == null ? null : new BitStorage(storage.getBitsPerEntry(), data.paletteType.getStorageSize(), storage.getData().clone());
        return new Chunk_v1_18(this.version, this.getBlockCount(), this.getFluidCount(), new DataPalette(palette, copy, data.paletteType), null);
    }

    @Add
    private void weft$verify(final Chunk_v1_18 common) {
        Sections.check("grim land: nobody has changed it", common.weft$shared && common.weft$sum() == this.weft$sum());
        final BaseChunk own = common.weft$own();
        boolean same = true;
        for (int i = 0; i < 4096; ++i) {
            final int x = i & 15, y = i >> 8, z = i >> 4 & 15, state = this.getBlockId(x, y, z);
            same &= common.getBlockId(x, y, z) == state && (own == null || own.getBlockId(x, y, z) == state);
        }
        Sections.check("grim land: the same blocks", same);
    }
}
