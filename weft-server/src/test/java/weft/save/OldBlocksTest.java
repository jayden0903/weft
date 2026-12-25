package weft.save;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.dataconverter.minecraft.converters.chunk.ConverterFlattenChunk;
import ca.spottedleaf.dataconverter.types.nbt.NBTMapType;
import java.util.Random;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.datafix.fixes.BlockStateData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class OldBlocksTest {

    @BeforeAll
    static void start() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** What CraftBukkit adds comes after Minecraft's own lines, as before. */
    @Test
    void namesOfOldBlocks() {
        assertEquals("minecraft:stone", BlockStateData.upgradeBlock(16));
        assertEquals("minecraft:oak_sign", BlockStateData.upgradeBlock(1008));
        assertEquals("minecraft:oak_sign", BlockStateData.upgradeBlock("minecraft:standing_sign"));
        assertEquals("15", BlockStateData.getTag(1023).get("Properties").get("rotation").asString(""));
    }

    @Test
    void theConverterHasItsPlace() {
        assertEquals(new ConverterFlattenChunk().getEncodedVersion(), OldBlocks.chunkConverter().getEncodedVersion());
    }

    private static CompoundTag oldChunk(final long seed) {
        final Random random = new Random(seed);
        final ListTag sections = new ListTag();
        for (int y = 0; y < 8; ++y) {
            final CompoundTag section = new CompoundTag();
            final byte[] blocks = new byte[4096];
            final byte[] data = new byte[2048];
            for (int i = 0; i < blocks.length; ++i) {
                blocks[i] = (byte) random.nextInt(y == 0 ? 256 : 1 + 30 * y);
            }
            random.nextBytes(data);
            section.putByte("Y", (byte) y);
            section.putByteArray("Blocks", blocks);
            section.putByteArray("Data", data);
            section.putByteArray("BlockLight", new byte[2048]);
            section.putByteArray("SkyLight", new byte[2048]);
            sections.add(section);
        }
        final CompoundTag level = new CompoundTag();
        level.putInt("xPos", 3);
        level.putInt("zPos", -7);
        level.put("Sections", sections);
        level.put("TileEntities", new ListTag());
        final CompoundTag chunk = new CompoundTag();
        chunk.putInt("DataVersion", 1343);
        chunk.put("Level", level);
        return chunk;
    }

    /** A chunk of 1.12 becomes the same one. */
    @Test
    void oldChunks() {
        for (long seed = 0; seed < 5; ++seed) {
            final CompoundTag expected = oldChunk(seed);
            final CompoundTag found = oldChunk(seed);
            assertEquals(expected, found);
            new ConverterFlattenChunk().convert(new NBTMapType(expected), 1343, 1451);
            OldBlocks.chunkConverter().convert(new NBTMapType(found), 1343, 1451);
            assertEquals(expected, found);
            assertNotEquals(oldChunk(seed), found);
            assertTrue(found.toString().contains("minecraft:"));
        }
    }
}
