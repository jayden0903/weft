package weft.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.server.level.ChunkMap;
import org.junit.jupiter.api.Test;

/** What plugins find in a tracker by its types. */
class TrackerMembersTest {

    /** ProtocolLib's EntityUtilities: the method of a tracker without a result that has a list and nothing else. Two of them, and it calls the wrong one now and then. */
    @Test
    void oneMethodUpdatesPlayers() throws Exception {
        final List<String> found = new ArrayList<>();
        for (final Method method : ChunkMap.TrackedEntity.class.getDeclaredMethods()) {
            if (method.getReturnType() == void.class && Arrays.equals(method.getParameterTypes(), new Class<?>[] {List.class})) {
                found.add(method.getName());
            }
        }
        assertEquals(List.of("updatePlayers"), found);
    }
}
