package weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.chunk.palette;

public class GlobalPalette implements Palette {

    public static final GlobalPalette INSTANCE = null;

    @Override
    public native int size();

    @Override
    public native int stateToId(int state);

    @Override
    public native int idToState(int id);

    @Override
    public native int getBits();
}
