package weft.compat.grim.sections.ac.grim.grimac.events.packets.worldreader;

import weft.compat.grim.sections.ac.grim.grimac.player.GrimPlayer;
import weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event.PacketSendEvent;
import weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.chunk.TileEntity;
import weft.compat.grim.sections.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.chunk.impl.v_1_18.Chunk_v1_18;
import weft.compat.ClassTemplate.Replace;

/** Reads the land that is sent to a player. */
public class BasePacketWorldReader {

    @Replace
    public void addChunkToCache(final PacketSendEvent event, final GrimPlayer player, final BaseChunk[] chunks, final boolean whole, final int x, final int z, final TileEntity[] tiles) {
        for (int i = 0; i < chunks.length; ++i) {
            if (chunks[i] instanceof final Chunk_v1_18 section) {
                chunks[i] = section.weft$common();
            }
        }
        this.weft$addChunkToCache(event, player, chunks, whole, x, z, tiles);
    }

    private native void weft$addChunkToCache(PacketSendEvent event, GrimPlayer player, BaseChunk[] chunks, boolean whole, int x, int z, TileEntity[] tiles);
}
