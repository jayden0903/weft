package weft.compat.grim;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import weft.compat.ClassTemplate;
import weft.compat.PatchedPlugin;

/** Puts {@link Settings} into GrimAC, where it reads its configuration. */
public final class SettingsPart implements PatchedPlugin {

    private static final String VERSION = "2.3.74";
    /** Where the stand-ins are, see {@link ClassTemplate}. */
    private static final String CODE = "weft/compat/grim/config/";
    private static final String GRIM = "ac/grim/grimac/";
    private static final String SHADED = GRIM + "shaded/";

    static final List<String> CHANGED = List.of(SHADED + "configuralize/DynamicConfig");

    /** Every class that is changed or relied on, see {@link weft.compat.ClassSum}: what the files are read into. A name with a slash in front is a library in GrimAC. */
    private static final String SUMS = """
        dc1cca55f50b0fec manager/config/ConfigManagerFileImpl
        f20f8968431924f6 /configuralize/DynamicConfig
        b7ec3e991089eb23 /configuralize/Provider
        6408601a31a40cc2 /configuralize/Source
        7a01daeb56b346b0 /maps/weak/Dynamic
        11d35e37feabfa5d /maps/weak/AbstractDynamic
        312f5a9985766126 /maps/weak/DynamicMap
        5c1f4ca3cc9d1875 /maps/weak/DynamicMap$Child
        30d2347f9a24c064 /maps/weak/DynamicList
        0252a9692a7992d2 /maps/weak/DynamicList$Child
        3291925c45716e93 /maps/weak/DynamicCollection
        6f5249be3aef896f /maps/weak/DynamicCollection$Child
        c8377957c9aede61 /maps/weak/DynamicSomething
        f0242b81356b79f8 /maps/weak/DynamicSomething$Child
        391520649ccef063 /maps/weak/DynamicNothing
        befe52be7ea6ece6 /maps/weak/DynamicChild
        e2af26b27d0a8967 /maps/weak/AbstractAbsence
        1eb44a0d25b474e9 /maps/weak/ChildAbsence
        """;

    @Override
    public String plugin() {
        return "GrimAC";
    }

    @Override
    public boolean on() {
        return Settings.SWITCH.enabled();
    }

    @Override
    public Map<String, String> table(final String version) {
        if (!version.equals(VERSION)) {
            return null;
        }
        final Map<String, String> out = new LinkedHashMap<>();
        for (final String line : SUMS.split("\n")) {
            final String name = line.substring(line.indexOf(' ') + 1);
            out.put(name.startsWith("/") ? SHADED + name.substring(1) : GRIM + name, line.substring(0, line.indexOf(' ')));
        }
        return out;
    }

    @Override
    public Map<String, byte[]> patch(final String version, final Map<String, byte[]> classes) throws IOException {
        final Map<String, byte[]> out = new HashMap<>();
        for (final String name : CHANGED) {
            try (final InputStream in = SettingsPart.class.getResourceAsStream('/' + CODE + name + ".class")) {
                out.put(name + ".class", ClassTemplate.apply(classes.get(name + ".class"), in.readAllBytes(), CODE, Map.of()));
            }
        }
        return out;
    }

    @Override
    public String items(final String version) {
        return "settings. Off: -Dweft.grim.settings=false";
    }
}
