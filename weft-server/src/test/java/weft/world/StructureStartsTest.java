package weft.world;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.server.level.ServerChunkCache;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/** Every chunk that arrives waits in a list until the level ticks. */
class StructureStartsTest {

    /** A level with areas ticks in another method than one without. It did not empty the list there: every chunk that had ever been loaded stayed in memory. */
    @Test
    void theListIsEmptiedInBothWaysALevelTicks() throws IOException {
        final ClassNode node = new ClassNode();
        new ClassReader(ServerChunkCache.class.getName()).accept(node, ClassReader.SKIP_DEBUG);
        final Set<String> ways = new TreeSet<>();
        for (final MethodNode method : node.methods) {
            for (final AbstractInsnNode instruction : method.instructions) {
                if (instruction.getOpcode() == Opcodes.INVOKEVIRTUAL && instruction instanceof final MethodInsnNode call && call.owner.equals("weft/world/StructureStarts") && call.name.equals("tick")) {
                    ways.add(method.name);
                }
            }
        }
        assertEquals(Set.of("tick", "weft$beforeAreas"), ways);
    }
}
