package weft.compat;

import com.mojang.logging.LogUtils;
import io.papermc.paper.plugin.entrypoint.Entrypoint;
import io.papermc.paper.plugin.entrypoint.LaunchEntryPointHandler;
import io.papermc.paper.plugin.provider.PluginProvider;
import io.papermc.paper.plugin.provider.type.spigot.SpigotPluginProvider;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.util.HashMap;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.bukkit.plugin.PluginDescriptionFile;
import org.slf4j.Logger;
import weft.skript.PerClass;
import weft.skript.SkriptPatches;

/**
 * Replaces methods of a known plugin while the server loads its classes. The jar of the plugin stays as it is.
 *
 * <p>All or nothing: before the first class of the plugin is defined, the sums ({@link ClassSum}) of all classes that
 * are changed or relied on are compared with those of the release that the replacements were written for. One mismatch,
 * and nothing is touched.</p>
 */
public final class ClassPatches {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Map<String, byte[]> NOTHING = Map.of();

    /** Which classes of this plugin object change, and what they become. A reload brings a new description. */
    private record Plan(PluginDescriptionFile plugin, Map<String, byte[]> patched) {
    }

    private static volatile Plan plan;

    private ClassPatches() {
    }

    /** The class file to define in place of the given one, usually the same. */
    public static byte[] apply(final PluginDescriptionFile plugin, final String path, final byte[] original) {
        if (!"Skript".equals(plugin.getName())) {
            return original;
        }
        Plan current = plan;
        if (current == null || current.plugin != plugin) {
            synchronized (ClassPatches.class) {
                current = plan;
                if (current == null || current.plugin != plugin) {
                    PerClass.forgetAll();
                    current = new Plan(plugin, make(plugin));
                    plan = current;
                }
            }
        }
        final byte[] patched = current.patched.get(path);
        return patched == null ? original : patched;
    }

    private static Map<String, byte[]> make(final PluginDescriptionFile plugin) {
        if (!SkriptPatches.ON.enabled()) {
            return NOTHING;
        }
        final String name = plugin.getName() + ' ' + plugin.getVersion();
        if (assertions()) {
            LOGGER.info("[Weft] {} runs unchanged: Java assertions are on", name);
            return NOTHING;
        }
        final Map<String, String> table = SkriptPatches.table(plugin.getVersion());
        if (table == null) {
            LOGGER.info("[Weft] {} is not known, runs unchanged", name);
            return NOTHING;
        }
        final JarFile jar = jar(plugin);
        if (jar == null) {
            LOGGER.info("[Weft] {} runs unchanged: its jar was not found", name);
            return NOTHING;
        }
        try {
            final Map<String, byte[]> classes = new HashMap<>();
            for (final Map.Entry<String, String> entry : table.entrySet()) {
                final String path = entry.getKey() + ".class";
                final JarEntry file = jar.getJarEntry(path);
                final byte[] bytes;
                if (file == null) {
                    bytes = null;
                } else {
                    try (final InputStream in = jar.getInputStream(file)) {
                        bytes = in.readAllBytes();
                    }
                }
                if (bytes == null || !ClassSum.of(bytes).equals(entry.getValue())) {
                    LOGGER.info("[Weft] {} is not the release that is known ({}), runs unchanged", name, entry.getKey());
                    return NOTHING;
                }
                classes.put(path, bytes);
            }
            final Map<String, byte[]> patched = SkriptPatches.patch(plugin.getVersion(), classes);
            LOGGER.info("[Weft] {} recognised, faster paths on: {}. Off: -Dweft.skript=false", name, SkriptPatches.items());
            return patched;
        } catch (final IOException | RuntimeException | LinkageError e) {
            LOGGER.error("[Weft] {} runs unchanged: could not prepare the faster paths", name, e);
            return NOTHING;
        }
    }

    private static JarFile jar(final PluginDescriptionFile plugin) {
        for (final PluginProvider<?> provider : LaunchEntryPointHandler.INSTANCE.get(Entrypoint.PLUGIN).getRegisteredProviders()) {
            if (provider instanceof final SpigotPluginProvider spigot && spigot.getMeta() == plugin) {
                return spigot.file();
            }
        }
        return null;
    }

    /** The replacements leave out what plugins only check with assertions on. */
    private static boolean assertions() {
        if (ClassPatches.class.desiredAssertionStatus()) {
            return true;
        }
        for (final String option : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            if (option.startsWith("-ea") || option.startsWith("-enableassertions")) {
                return true;
            }
        }
        return false;
    }
}
