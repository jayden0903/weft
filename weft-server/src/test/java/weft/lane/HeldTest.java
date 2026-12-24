package weft.lane;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HeldTest {

    /** If one of them gets another name its gate still holds, but then everybody rests again, and nobody would notice. */
    @Test
    void whoeverIsNamedIsThere() throws ClassNotFoundException {
        for (final Set<String> names : List.of(Held.LOOKS, Held.MAKES)) {
            assertFalse(names.isEmpty());
            for (final String name : names) {
                final int dot = name.lastIndexOf('.');
                final Class<?> owner = Class.forName(name.substring(0, dot), false, HeldTest.class.getClassLoader());
                assertTrue(Arrays.stream(owner.getDeclaredMethods()).anyMatch(method -> method.getName().equals(name.substring(dot + 1))), name);
            }
        }
    }

    @Test
    void whoeverIsNotNamedIsUnknown() {
        assertFalse(Held.isLook());
        assertFalse(Held.isNew());
        assertFalse(Held.LOOKS.contains("org.bukkit.craftbukkit.block.CraftBlock.setType"));
        assertFalse(Held.LOOKS.contains("org.bukkit.craftbukkit.block.CraftBlock.setBlockData"));
    }
}
