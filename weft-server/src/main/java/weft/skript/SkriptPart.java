package weft.skript;

import java.io.IOException;
import java.util.Map;
import weft.compat.PatchedPlugin;

/** The faster methods of Skript, see {@link SkriptPatches}. */
public final class SkriptPart implements PatchedPlugin {

    @Override
    public String plugin() {
        return "Skript";
    }

    @Override
    public boolean on() {
        return SkriptPatches.ON.enabled();
    }

    @Override
    public Map<String, String> table(final String version) {
        return SkriptPatches.table(version);
    }

    @Override
    public Map<String, byte[]> patch(final String version, final Map<String, byte[]> classes) throws IOException {
        PerClass.forgetAll(); // the classes of the Skript before
        return SkriptPatches.patch(version, classes);
    }

    @Override
    public String items(final String version) {
        return SkriptPatches.items(version) + ". Off: -Dweft.skript=false";
    }
}
