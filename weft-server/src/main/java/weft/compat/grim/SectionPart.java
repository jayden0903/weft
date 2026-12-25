package weft.compat.grim;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import weft.compat.ClassTemplate;
import weft.compat.PatchedPlugin;

/** Puts {@link Sections} into GrimAC: where it has read a chunk, and where it is about to change a block. */
public final class SectionPart implements PatchedPlugin {

    private static final String VERSION = "2.3.74";
    /** Where the stand-ins are, see {@link ClassTemplate}. */
    private static final String CODE = "weft/compat/grim/sections/";
    private static final String GRIM = "ac/grim/grimac/";
    private static final String LAND = GRIM + "shaded/com/github/retrooper/packetevents/protocol/world/chunk/";

    static final List<String> CHANGED = List.of(GRIM + "events/packets/worldreader/BasePacketWorldReader", GRIM + "utils/chunks/ChunkSectionCache", LAND + "impl/v_1_18/Chunk_v1_18");

    /** Every class that is changed or relied on, see {@link weft.compat.ClassSum}: all that reads or changes the land. A name with a slash in front is from PacketEvents. */
    private static final String SUMS = """
        7e1f6dcda13e6e26 events/packets/worldreader/BasePacketWorldReader
        312688c61844e9db events/packets/worldreader/PacketWorldReaderEighteen
        345e0891e00a93be events/packets/PacketPlayerRespawn
        52584b2c88cb296d utils/chunks/ChunkSectionCache
        80c321d632f0664a utils/chunks/Column
        83b7c5842afc9924 utils/latency/CompensatedWorld
        c4ba934dd46e68c5 utils/nmsutil/Collisions
        bad44d8563428b6f predictionengine/EntityFluidInteraction
        89073e7401d5b007 predictionengine/blockeffects/CompensatedGeysers
        acc0c8393ba171e0 /BaseChunk
        d4513bb7a4f4754f /impl/v_1_18/Chunk_v1_18
        9c1f9f73b38dd8fc /reader/impl/ChunkReader_v1_18
        28bcc317559cbd63 /palette/DataPalette
        fed2e12ce0a48506 /palette/GlobalPalette
        d6319acd7c9c3b81 /palette/ListPalette
        c020e3779fd8ccc9 /palette/MapPalette
        b354bfb1275c73e4 /palette/Int2IntHashMap
        c70dafc33d8f4ca5 /palette/Palette
        2a8324da1547ede0 /palette/PaletteType
        5a6b8d9ac538b461 /palette/SingletonPalette
        449f46eb9dfd5122 /storage/BaseStorage
        d1fccb1dde1f67bf /storage/BitStorage
        """;

    @Override
    public String plugin() {
        return "GrimAC";
    }

    @Override
    public boolean on() {
        return Sections.SWITCH.enabled();
    }

    @Override
    public Map<String, String> table(final String version) {
        if (!version.equals(VERSION)) {
            return null;
        }
        final Map<String, String> out = new LinkedHashMap<>();
        for (final String line : SUMS.split("\n")) {
            final String name = line.substring(line.indexOf(' ') + 1);
            out.put(name.startsWith("/") ? LAND + name.substring(1) : GRIM + name, line.substring(0, line.indexOf(' ')));
        }
        return out;
    }

    @Override
    public Map<String, byte[]> patch(final String version, final Map<String, byte[]> classes) throws IOException {
        final Map<String, byte[]> out = new HashMap<>();
        for (final String name : CHANGED) {
            try (final InputStream in = SectionPart.class.getResourceAsStream('/' + CODE + name + ".class")) {
                out.put(name + ".class", ClassTemplate.apply(classes.get(name + ".class"), in.readAllBytes(), CODE, Map.of()));
            }
        }
        return out;
    }

    @Override
    public String items(final String version) {
        return "land. Off: -Dweft.grim.land=false";
    }
}
