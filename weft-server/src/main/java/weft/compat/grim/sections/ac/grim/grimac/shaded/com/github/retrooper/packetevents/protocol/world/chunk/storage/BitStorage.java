package weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.chunk.storage;

public class BitStorage extends BaseStorage {

    public BitStorage(final int bitsPerEntry, final int size, final long[] data) {
    }

    @Override
    public native long[] getData();

    @Override
    public native int getBitsPerEntry();
}
