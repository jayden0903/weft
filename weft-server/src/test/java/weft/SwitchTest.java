package weft;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import weft.entity.CartRest;
import weft.entity.DataMirror;
import weft.entity.ItemRest;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Switches that read what another one keeps up to date. The options are read once, so each case is a process of its own. */
class SwitchTest {

    /** Prints which of the switches are on. */
    public static final class Prints {

        public static void main(final String[] args) {
            System.out.println("mirror " + DataMirror.SWITCH.enabled() + " items " + ItemRest.SWITCH.enabled() + " carts " + CartRest.SWITCH.enabled());
        }
    }

    private static String with(final String... options) throws Exception {
        final List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", System.getProperty("java.class.path")));
        command.addAll(List.of(options));
        command.add(Prints.class.getName());
        final Process process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.to(File.createTempFile("switches", ".txt"))).start();
        final List<String> lines = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).lines().filter(line -> line.startsWith("mirror ")).toList();
        assertEquals(0, process.waitFor());
        return String.join("|", lines);
    }

    /** Without the mirror nobody tells an item or a cart that its data has changed: it stayed at rest, and an item was lost with an error in the log. */
    @Test
    void nothingRestsUntold() throws Exception {
        assertEquals("mirror true items true carts true", with());
        assertEquals("mirror false items false carts false", with("-Dweft.datamirror=false"));
        assertEquals("mirror false items false carts false", with("-Dweft.datamirror=false", "-Dweft.itemrest=true", "-Dweft.cartrest=true"));
        assertEquals("mirror true items false carts true", with("-Dweft.itemrest=false"));
        assertEquals("mirror false items false carts false", with("-Dweft.all=false"));
    }
}
