package weft.player;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;

/** What is remembered of players who may never come. */
class JoinChunksTest {

    /** Up to 1,000 players who left during the configuration phase kept the worlds they were expected in, also those that had been unloaded since. */
    @Test
    void whoNeverComesKeepsNoWorld() {
        int maps = 0;
        for (final Field field : JoinChunks.class.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) || !(field.getGenericType() instanceof final ParameterizedType type)) {
                continue;
            }
            for (final Type argument : type.getActualTypeArguments()) {
                if (argument instanceof final Class<?> kept && kept.isRecord()) {
                    ++maps;
                    for (final RecordComponent component : kept.getRecordComponents()) {
                        assertFalse(Level.class.isAssignableFrom(component.getType()), field.getName() + " keeps " + component);
                    }
                }
            }
        }
        assertTrue(maps > 0);
    }
}
