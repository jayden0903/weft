package weft.compat;

import java.io.IOException;
import java.util.Map;

/**
 * One set of faster methods for a known plugin, see {@link ClassPatches}. A plugin may have several. Each is all or nothing for itself, and no
 * class file belongs to two of them.
 */
public interface PatchedPlugin {

    /** The name of the plugin, as in its {@code plugin.yml}. */
    String plugin();

    /** Whether it is wanted at all. */
    boolean on();

    /** Class name to {@link ClassSum} for every class of this version that is changed or relied on; null if the version is unknown. */
    Map<String, String> table(String version);

    /**
     * The changed ones among these classes, by path. Called before the first class of the plugin is defined, again after a reload.
     *
     * @param classes all of {@link #table}, by path
     */
    Map<String, byte[]> patch(String version, Map<String, byte[]> classes) throws IOException;

    /** What the log says is on, and how to turn it off. */
    String items(String version);
}
