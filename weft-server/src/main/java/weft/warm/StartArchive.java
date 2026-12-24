package weft.warm;

import com.sun.management.HotSpotDiagnosticMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import weft.Switch;

/**
 * Looks after Java's archive of loaded classes, if the server is started with
 * {@code -XX:+AutoCreateSharedArchive -XX:SharedArchiveFile=weft.jsa -XX:+VerifySharedSpaces}: Java writes it when the server stops and reads it at the next start, which then
 * needs about a fifth less processor time.
 *
 * <p>Java only writes the file anew if it is missing or belongs to another Java. After an update of the server, or if the file is damaged, Java ignores it at every start and
 * leaves it there for good. And the first run that ends writes it, even if that run only said that the EULA is not accepted: such a file lacks half of the classes and stays as
 * well. So a file that Java does not use, or that no run wrote which came up, is deleted here, and the next run writes a new one. A small file beside it says that the run
 * that wrote the archive came up. Without those options nothing happens.</p>
 */
public final class StartArchive {

    private static final Switch SWITCH = Switch.of("warm.archive", true);
    private static final Logger LOGGER = LoggerFactory.getLogger(StartArchive.class);
    private static Path note;

    private StartArchive() {
    }

    /** Called once, before the server loads. Must never stop it from starting. */
    public static void check() {
        if (!SWITCH.enabled()) {
            return;
        }
        try {
            // the options as they were given: Java changes AutoCreateSharedArchive itself
            String file = null;
            boolean auto = false;
            boolean verify = false;
            boolean agent = false;
            for (final String option : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
                if (option.startsWith("-XX:SharedArchiveFile=")) {
                    file = option.substring("-XX:SharedArchiveFile=".length());
                } else if (option.endsWith("AutoCreateSharedArchive")) {
                    auto = option.equals("-XX:+AutoCreateSharedArchive");
                } else if (option.endsWith("VerifySharedSpaces")) {
                    verify = option.equals("-XX:+VerifySharedSpaces");
                } else if (option.startsWith("-javaagent:") || option.startsWith("-agentlib:") || option.startsWith("-agentpath:")) {
                    agent = true;
                }
            }
            if (!auto || file == null || file.isEmpty()) {
                return;
            }
            if (!verify) {
                LOGGER.warn("The start command lacks -XX:+VerifySharedSpaces: if {} gets damaged on the disk, Java may crash at the start until the file is deleted", file);
            }
            if (agent) {
                // Java reads an archive with an agent, but it ends before the server starts if there is none to read: whatever is there has to stay
                LOGGER.warn("The start command has an agent (-javaagent, -agentlib or -agentpath): if {} is missing, Java ends at once. Take -XX:+AutoCreateSharedArchive out of it", file);
                return;
            }
            final Path archive = Path.of(file);
            note = keep(archive, used(), writes());
        } catch (final Throwable reason) { // another Java, no right to write: the start is as long as without the archive
            LOGGER.debug("No look at the archive of loaded classes", reason);
        }
    }

    /** Called once, when the server is up. */
    public static void up() {
        if (note == null) {
            return;
        }
        try {
            Files.writeString(note, "The archive of loaded classes beside this file was written by a run that came up.\n");
        } catch (final Throwable reason) {
            LOGGER.debug("No note beside the archive of loaded classes", reason);
        }
        note = null;
    }

    /** Deletes an archive that is of no use. Returns the note that has to be written when the server is up, null if there is one already. */
    static Path keep(final Path archive, final boolean used, final boolean writes) throws java.io.IOException {
        final Path note = archive.resolveSibling(archive.getFileName() + ".up");
        if (used && Files.exists(note)) {
            return null;
        }
        Files.deleteIfExists(note);
        // if Java found no file it writes one when this run ends; one that is there now comes from the run before, which may still be at it
        if (!writes && Files.isRegularFile(archive)) {
            Files.delete(archive);
            LOGGER.info("The archive of loaded classes {} {} and was deleted, Java writes a new one when this run or the next one ends", archive, used ? "comes from a run that did not come up" : "does not fit this server file or is damaged");
        }
        return note;
    }

    /** Java turns AutoCreateSharedArchive off if it uses the file, and also if the file has no head; then it gives up its own archive as well and does not say "sharing". */
    private static boolean used() {
        return !Boolean.parseBoolean(option("AutoCreateSharedArchive")) && System.getProperty("java.vm.info", "").contains("sharing");
    }

    private static boolean writes() {
        return !option("ArchiveClassesAtExit").isEmpty();
    }

    private static String option(final String name) {
        return ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class).getVMOption(name).getValue();
    }
}
