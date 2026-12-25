package weft.save;

import ca.spottedleaf.dataconverter.converters.DataConverter;
import ca.spottedleaf.dataconverter.minecraft.MCVersions;
import ca.spottedleaf.dataconverter.minecraft.converters.chunk.ConverterFlattenChunk;
import ca.spottedleaf.dataconverter.types.MapType;
import weft.Switch;

/**
 * The two tables with the names that blocks had before Minecraft 1.13 are made when something so old is read for the first time, a chunk, an item or the material of an old plugin. Paper makes both
 * at every start, 8,000 pieces of text to read and 15 MB to keep, and most servers never need them.
 */
public final class OldBlocks {

    public static final Switch SWITCH = Switch.of("oldblocks", true);

    private OldBlocks() {
    }

    private static final class Late {

        private static final ConverterFlattenChunk CONVERTER = new ConverterFlattenChunk();
    }

    /** What makes a new chunk of one from before 1.13. */
    public static DataConverter<MapType<String>, MapType<String>> chunkConverter() {
        if (!SWITCH.enabled()) {
            return Late.CONVERTER;
        }
        return new DataConverter<>(MCVersions.V17W47A, 1) { // as in ConverterFlattenChunk

            @Override
            public MapType<String> convert(final MapType<String> data, final long sourceVersion, final long toVersion) {
                return Late.CONVERTER.convert(data, sourceVersion, toVersion);
            }
        };
    }
}
