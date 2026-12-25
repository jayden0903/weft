package weft.net;

import ca.spottedleaf.moonrise.patches.starlight.light.SWMRNibbleArray;
import ca.spottedleaf.moonrise.patches.starlight.light.StarLightInterface;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.SectionPos;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.lighting.LevelLightEngine;
import weft.Switch;
import weft.Verify;

/**
 * Collects the light of a chunk for a packet. Paper asks the light engine for one section at a time, which looks up the
 * chunk every time and hands out a copy, and then copies that copy. Here the chunk is looked up once and the array of
 * the one copy goes into the packet: nobody else has seen it.
 */
public final class LightData {

    public static final Switch SWITCH = Switch.of("lightcopy", true);

    private LightData() {
    }

    /**
     * Fills the empty lists and masks of a packet.
     *
     * @param skyLight   the sections to include, null for all of them
     * @param blockLight the same for block light
     * @return false if this is not the server's own light engine, nothing has been filled then
     */
    public static boolean collect(
        final ChunkPos pos, final LevelLightEngine engine, @Nullable final BitSet skyLight, @Nullable final BitSet blockLight,
        final BitSet skyMask, final BitSet blockMask, final BitSet emptySkyMask, final BitSet emptyBlockMask,
        final List<byte[]> skyUpdates, final List<byte[]> blockUpdates
    ) {
        return collect(pos, engine, skyLight, blockLight, skyMask, blockMask, emptySkyMask, emptyBlockMask, skyUpdates, blockUpdates, false);
    }

    /** {@link #collect} for all sections, with the arrays of the chunk itself. */
    public static boolean collectLent(
        final ChunkPos pos, final LevelLightEngine engine, final BitSet skyMask, final BitSet blockMask, final BitSet emptySkyMask, final BitSet emptyBlockMask,
        final List<byte[]> skyUpdates, final List<byte[]> blockUpdates
    ) {
        return collect(pos, engine, null, null, skyMask, blockMask, emptySkyMask, emptyBlockMask, skyUpdates, blockUpdates, true);
    }

    private static boolean collect(
        final ChunkPos pos, final LevelLightEngine engine, @Nullable final BitSet skyLight, @Nullable final BitSet blockLight,
        final BitSet skyMask, final BitSet blockMask, final BitSet emptySkyMask, final BitSet emptyBlockMask,
        final List<byte[]> skyUpdates, final List<byte[]> blockUpdates, final boolean lent
    ) {
        if (!isServerEngine(engine)) {
            return false;
        }
        final StarLightInterface light = engine.starlight$getLightEngine();
        final int sections = engine.getLightSectionCount();
        final ChunkAccess chunk = light.getAnyChunkNow(pos.x, pos.z);
        if (chunk == null) {
            return true;
        }
        if (light.hasSkyLight() && hasSky(chunk)) {
            collect(chunk.starlight$getSkyNibbles(), sections, skyLight, skyMask, emptySkyMask, skyUpdates, lent);
        }
        if (light.hasBlockLight()) {
            collect(chunk.starlight$getBlockNibbles(), sections, blockLight, blockMask, emptyBlockMask, blockUpdates, lent);
        }
        return true;
    }

    /** Whether the light comes from the chunk's own arrays: a plugin may have replaced parts of the light engine. */
    static boolean isServerEngine(final LevelLightEngine engine) {
        final StarLightInterface light = engine.starlight$getLightEngine();
        return light.getWorld() instanceof ServerLevel && light.lightEngine == engine
            && engine.getLayerListener(LightLayer.SKY) == light.getSkyReader() && engine.getLayerListener(LightLayer.BLOCK) == light.getBlockReader()
            && engine.getMinLightSection() == light.minLightSection && engine.getLightSectionCount() == light.maxLightSection - light.minLightSection + 1;
    }

    /** The conditions of the sky light reader in {@link StarLightInterface}. The one for block light has none. */
    static boolean hasSky(final ChunkAccess chunk) {
        return chunk.isLightCorrect() && chunk.getPersistedStatus().isOrAfter(ChunkStatus.LIGHT) && chunk.starlight$getSkyEmptinessMap() != null;
    }

    private static void collect(
        final SWMRNibbleArray[] nibbles, final int sections, @Nullable final BitSet include,
        final BitSet mask, final BitSet emptyMask, final List<byte[]> updates, final boolean lent
    ) {
        for (int i = 0; i < sections; ++i) {
            if (include != null && !include.get(i)) {
                continue;
            }
            final DataLayer data = lent ? nibbles[i].weft$lentNibble() : nibbles[i].toVanillaNibble(); // that one is a copy already
            if (data == null) {
                continue;
            }
            if (data.isEmpty()) {
                emptyMask.set(i);
            } else {
                mask.set(i);
                updates.add(data.getData());
            }
        }
    }

    /** Verify mode: collects everything again the way Paper does. */
    public static void verify(
        final ClientboundLightUpdatePacketData data, final ChunkPos pos, final LevelLightEngine engine,
        @Nullable final BitSet skyLight, @Nullable final BitSet blockLight
    ) {
        String difference = null;
        for (int attempt = 0; attempt < 3; ++attempt) { // the light threads may change something in between
            difference = difference(attempt == 0 ? data : null, pos, engine, skyLight, blockLight);
            if (difference == null) {
                break;
            }
        }
        final String found = difference;
        Verify.check("lightcopy", found == null, () -> found + " of chunk " + pos);
    }

    @Nullable
    static String difference(
        @Nullable final ClientboundLightUpdatePacketData data, final ChunkPos pos, final LevelLightEngine engine,
        @Nullable final BitSet skyLight, @Nullable final BitSet blockLight
    ) {
        final BitSet[] masks;
        final List<byte[]> sky;
        final List<byte[]> block;
        if (data != null) {
            masks = new BitSet[] {data.getSkyYMask(), data.getBlockYMask(), data.getEmptySkyYMask(), data.getEmptyBlockYMask()};
            sky = data.getSkyUpdates();
            block = data.getBlockUpdates();
        } else {
            masks = new BitSet[] {new BitSet(), new BitSet(), new BitSet(), new BitSet()};
            sky = new ArrayList<>();
            block = new ArrayList<>();
            collect(pos, engine, skyLight, blockLight, masks[0], masks[1], masks[2], masks[3], sky, block);
        }
        final BitSet[] expectedMasks = {new BitSet(), new BitSet(), new BitSet(), new BitSet()};
        final List<byte[]> expectedSky = new ArrayList<>();
        final List<byte[]> expectedBlock = new ArrayList<>();
        for (int i = 0; i < engine.getLightSectionCount(); ++i) {
            if (skyLight == null || skyLight.get(i)) {
                original(pos, engine, LightLayer.SKY, i, expectedMasks[0], expectedMasks[2], expectedSky);
            }
            if (blockLight == null || blockLight.get(i)) {
                original(pos, engine, LightLayer.BLOCK, i, expectedMasks[1], expectedMasks[3], expectedBlock);
            }
        }
        if (!Arrays.equals(masks, expectedMasks)) {
            return "masks";
        }
        return !same(sky, expectedSky) ? "sky light" : !same(block, expectedBlock) ? "block light" : null;
    }

    /** {@code ClientboundLightUpdatePacketData.prepareSectionData} */
    private static void original(
        final ChunkPos pos, final LevelLightEngine engine, final LightLayer layer, final int index, final BitSet mask, final BitSet emptyMask, final List<byte[]> updates
    ) {
        final DataLayer data = engine.getLayerListener(layer).getDataLayerData(SectionPos.of(pos, engine.getMinLightSection() + index));
        if (data != null) {
            if (data.isEmpty()) {
                emptyMask.set(index);
            } else {
                mask.set(index);
                updates.add(data.copy().getData());
            }
        }
    }

    private static boolean same(final List<byte[]> a, final List<byte[]> b) {
        return Arrays.deepEquals(a.toArray(), b.toArray());
    }
}
