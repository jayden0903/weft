package weft.compat.grim.sections.ac.grim.grimac.utils.chunks;

import weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;

public class Column {

    public native BaseChunk[] chunks();

    public native long[] sectionKeys();
}
