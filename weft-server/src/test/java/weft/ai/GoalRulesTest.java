package weft.ai;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The table of {@link GoalRules} names classes by strings: it has to name each goal class of the server, and nothing else. */
class GoalRulesTest {

    private static final String PACKAGE = "net/minecraft/world/entity/";

    @Test
    void everyGoalClassHasARule() throws IOException, URISyntaxException {
        final Set<String> missing = new TreeSet<>();
        final Set<String> existing = new TreeSet<>();
        final Path place = Path.of(Goal.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        if (Files.isDirectory(place)) {
            collect(place, existing);
        } else {
            try (FileSystem jar = FileSystems.newFileSystem(URI.create("jar:" + place.toUri()), java.util.Map.of())) {
                collect(jar.getPath("/"), existing);
            }
        }
        final Set<String> unknown = new TreeSet<>(GoalRules.names());
        for (final String name : existing) {
            if (!unknown.remove(name)) {
                missing.add(name);
            }
        }
        assertTrue(existing.size() > 150, () -> "found only " + existing);
        assertEquals(Set.of(), missing, "goal classes without a rule");
        assertEquals(Set.of(), unknown, "rules for classes that do not exist");
    }

    /** {@link GoalDraws} only believes a goal that says which mob it belongs to. */
    @Test
    void everyGoalNamesItsMob() throws ClassNotFoundException {
        final Set<String> nameless = new TreeSet<>();
        for (final String name : GoalRules.names()) {
            if (GoalDraws.owners(Class.forName(PACKAGE.replace('/', '.') + name, false, Goal.class.getClassLoader())).length == 0) {
                nameless.add(name);
            }
        }
        assertEquals(Set.of(), nameless);
    }

    private static void collect(final Path root, final Set<String> goals) throws IOException {
        try (Stream<Path> files = Files.walk(root.resolve(PACKAGE))) {
            files.map(file -> root.relativize(file).toString()).filter(file -> file.endsWith(".class")).forEach(file -> {
                final String name = file.substring(0, file.length() - ".class".length());
                try {
                    final Class<?> type = Class.forName(name.replace('/', '.'), false, Goal.class.getClassLoader());
                    if (Goal.class.isAssignableFrom(type) && !Modifier.isAbstract(type.getModifiers()) && !WrappedGoal.class.isAssignableFrom(type)
                        && !type.getName().startsWith("net.minecraft.world.entity.ai.goal.GoalSelector$")) {
                        goals.add(name.substring(PACKAGE.length()).replace('/', '.'));
                    }
                } catch (final ClassNotFoundException e) {
                    throw new UncheckedIOException(new IOException(e));
                }
            });
        }
    }
}
