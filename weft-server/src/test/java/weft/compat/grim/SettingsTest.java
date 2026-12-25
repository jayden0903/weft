package weft.compat.grim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import weft.compat.ClassSum;

/** GrimAC's configuration as it is and with {@link SettingsPart}, asked the same questions. */
class SettingsTest {

    private static final String NAME = "ac.grim.grimac.shaded.configuralize.DynamicConfig";

    private static Class<?> load(final JarFile jar, final Map<String, byte[]> changed) throws Exception {
        return Class.forName(NAME, true, new ClassLoader(SettingsTest.class.getClassLoader()) {
            @Override
            protected Class<?> findClass(final String name) throws ClassNotFoundException {
                final String path = name.replace('.', '/') + ".class";
                try {
                    byte[] bytes = changed.get(path);
                    if (bytes == null) {
                        if (jar.getJarEntry(path) == null) {
                            throw new ClassNotFoundException(name);
                        }
                        bytes = jar.getInputStream(jar.getJarEntry(path)).readAllBytes();
                    }
                    return this.defineClass(name, bytes, 0, bytes.length);
                } catch (final java.io.IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }

            @Override
            protected java.net.URL findResource(final String name) {
                try {
                    return jar.getJarEntry(name) == null ? null : java.net.URI.create("jar:" + new File(jar.getName()).toURI() + "!/" + name).toURL();
                } catch (final java.net.MalformedURLException e) {
                    return null;
                }
            }
        });
    }

    private static String ask(final Object config, final String method, final Class<?> type, final String key, final Object otherwise) throws Exception {
        try {
            final Object answer = type == null ? config.getClass().getMethod(method, String.class).invoke(config, key) : config.getClass().getMethod(method, String.class, type).invoke(config, key, otherwise);
            return String.valueOf(method.equals("dget") ? answer.getClass().getMethod("asObject").invoke(answer) : answer);
        } catch (final InvocationTargetException e) {
            return e.getCause().toString();
        }
    }

    private static List<String> answers(final Object config, final List<String> keys) throws Exception {
        final List<String> out = new ArrayList<>();
        for (int round = 0; round < 3; ++round) {
            for (final String key : keys) {
                out.add(key + ": " + ask(config, "dget", null, key, null) + ' ' + ask(config, "getElse", Object.class, key, "none") + ' ' + ask(config, "getStringElse", String.class, key, "none") + ' '
                    + ask(config, "getDoubleElse", double.class, key, 1.5) + ' ' + ask(config, "getIntElse", int.class, key, 7) + ' ' + ask(config, "getLongElse", long.class, key, 8L) + ' '
                    + ask(config, "getBooleanElse", boolean.class, key, true) + ' ' + ask(config, "getStringListElse", List.class, key, List.of("none")) + ' ' + ask(config, "getString", null, key, null));
            }
        }
        return out;
    }

    @Test
    void theAnswersAreTheSame(@TempDir final Path folder) throws Exception {
        final String file = System.getProperty("weft.test.grim");
        assumeTrue(file != null, "needs -Dweft.test.grim=<jar of GrimAC 2.3.74>");
        final SettingsPart part = new SettingsPart();
        final Map<String, byte[]> classes = new HashMap<>();
        try (final JarFile jar = new JarFile(Path.of(file).toFile())) {
            for (final Map.Entry<String, String> entry : part.table("2.3.74").entrySet()) {
                final byte[] bytes = jar.getInputStream(jar.getJarEntry(entry.getKey() + ".class")).readAllBytes();
                assertEquals(entry.getValue(), ClassSum.of(bytes), entry.getKey());
                classes.put(entry.getKey() + ".class", bytes);
            }
            final List<Object> configs = new ArrayList<>();
            final List<File> settings = new ArrayList<>();
            for (final Map<String, byte[]> changed : List.of(Map.<String, byte[]>of(), part.patch("2.3.74", classes))) {
                final Class<?> type = load(jar, changed);
                final Object config = type.getConstructor().newInstance();
                for (final String name : List.of("config", "messages", "punishments")) {
                    final File at = folder.resolve(changed.size() + name + ".yml").toFile();
                    settings.add(at);
                    type.getMethod("addSource", Class.class, String.class, File.class).invoke(config, type, name, at);
                }
                type.getMethod("saveAllDefaults").invoke(config);
                configs.add(config);
            }
            final List<String> keys = new ArrayList<>(List.of("", ".", "nothing", "nothing.at.all", "Simulation.nothing", "new.key", "new"));
            for (final String line : Files.readAllLines(settings.get(0).toPath())) {
                if (line.matches("[\\w-]+:.*")) {
                    keys.add(line.substring(0, line.indexOf(':')));
                }
            }
            keys.addAll(List.of("Simulation.threshold", "Simulation.immediate-setback-threshold", "Phase.setbackvl", "TickTimer.setbackvl", "Punishments.Simulation.checks", "prefix", "history.aggregate-similar-violations"));
            assertTrue(keys.size() > 15, keys::toString);
            // before anything is loaded
            assertEquals(answers(configs.get(0), keys), answers(configs.get(1), keys));
            for (int round = 0; round < 3; ++round) {
                for (final Object config : configs) {
                    config.getClass().getMethod("loadAll").invoke(config);
                }
                final List<String> expected = answers(configs.get(0), keys);
                assertEquals(expected, answers(configs.get(1), keys));
                assertNotNull(expected);
                for (final File at : settings) {
                    if (at.getName().endsWith("config.yml")) {
                        Files.writeString(at.toPath(), round == 0 ? "new:\n  key: 3\nSimulation:\n  threshold: 0.7\n" : "Simulation:\n  nothing: yes\nnothing: 5\n");
                    }
                }
            }
        }
    }
}
