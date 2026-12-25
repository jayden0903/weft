package weft.save;

import com.mojang.logging.LogUtils;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.regex.Pattern;
import weft.save.PlayerFiles.Kind;

/**
 * Finds plugins that open the files of players themselves. Every class of a plugin comes by before it is defined, so before anything of it can run. It counts if one of its texts
 * names the folder ({@code new File(world, "playerdata")}, {@code world + "/stats/" + id + ".json"}), or if it asks the server where the folder is. A text that means something else
 * costs a little time in every save, nothing more. The bare words {@code stats} and {@code advancements} are commands of many plugins, so they only count in a class that has to do
 * with files. Whoever is missed still finds the files of a player who left, see {@link PlayerFiles#left}.
 */
public final class FileReaders {

    private static final Pattern DATA = folder("playerdata");
    private static final Pattern STATISTICS = folder("stats");
    private static final Pattern ADVANCEMENTS = folder("advancements");

    /**
     * SkBee loads this class at every start, with or without a script that uses it. It only opens the file after {@code OfflinePlayer.hasPlayedBefore} of the same player
     * ({@code NBTApi.getNBTOfflinePlayer}), and the server waits for the file there.
     */
    private static final String SKBEE = "com.shanebeestudios.skbee.api.nbt.NBTCustomOfflinePlayer";

    private static volatile int kinds;

    private FileReaders() {
    }

    /** The kinds that some plugin may read, one bit each. */
    static int kinds() {
        return kinds;
    }

    /** Any thread. */
    public static void look(final byte[] classBytes) {
        final int found = find(classBytes) & ~kinds;
        if (found == 0) {
            return;
        }
        final String name = name(classBytes);
        if (name.equals(SKBEE)) {
            return;
        }
        synchronized (FileReaders.class) {
            kinds |= found;
        }
        PlayerFiles.awaitThere(); // the class can not run yet
        for (final Kind kind : Kind.values()) {
            if ((found & 1 << kind.ordinal()) != 0) {
                LogUtils.getLogger().info("[Weft] The class {} of a plugin names the folder of the players' {}: these files are written at once from now on, as in Paper",
                    name, kind.name().toLowerCase(java.util.Locale.ROOT));
            }
        }
    }

    private static Pattern folder(final String name) {
        return Pattern.compile("(^|[/\\\\\\x01])" + name + "($|[/\\\\\\x01])"); // 1: a variable in a text that is put together
    }

    /** Which kinds of files a class names. */
    static int find(final byte[] classBytes) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(classBytes))) {
            if (in.readInt() != 0xCAFEBABE) {
                return 0;
            }
            in.readInt();
            final int size = in.readUnsignedShort();
            final String[] texts = new String[size];
            final int[] literals = new int[size];
            final int[] classes = new int[size];
            int count = 0;
            int classCount = 0;
            for (int i = 1; i < size; ++i) {
                switch (in.readUnsignedByte()) {
                    case 1 -> texts[i] = in.readUTF();
                    case 8 -> literals[count++] = in.readUnsignedShort();
                    case 7 -> classes[classCount++] = in.readUnsignedShort();
                    case 16, 19, 20 -> in.skipNBytes(2);
                    case 15 -> in.skipNBytes(3);
                    case 3, 4, 9, 10, 11, 12, 17, 18 -> in.skipNBytes(4);
                    case 5, 6 -> {
                        in.skipNBytes(8);
                        ++i;
                    }
                    default -> {
                        return 0; // the class loader will complain
                    }
                }
            }
            boolean files = false;
            for (int i = 0; i < classCount; ++i) {
                final String type = texts[classes[i]];
                files |= type.equals("java/io/File") || type.startsWith("java/nio/file/") || type.startsWith("kotlin/io/");
            }
            int found = 0;
            for (int i = 0; i < count; ++i) {
                final String text = texts[literals[i]];
                found |= text.contains("playerdata") && DATA.matcher(text).find() || text.equals("playerDir") ? bit(Kind.DATA) : 0;
                found |= text.contains("stats") && (files || !text.equals("stats")) && STATISTICS.matcher(text).find() ? bit(Kind.STATISTICS) : 0;
                found |= text.contains("advancements") && (files || !text.equals("advancements")) && ADVANCEMENTS.matcher(text).find() ? bit(Kind.ADVANCEMENTS) : 0;
            }
            for (final String text : texts) {
                if (text != null) {
                    switch (text) { // names of members, also as text for reflection
                        case "getPlayerDir", "PLAYER_DATA_DIR" -> found |= bit(Kind.DATA);
                        case "PLAYER_STATS_DIR" -> found |= bit(Kind.STATISTICS);
                        case "PLAYER_ADVANCEMENTS_DIR" -> found |= bit(Kind.ADVANCEMENTS);
                        default -> {
                        }
                    }
                }
            }
            return found;
        } catch (final IOException e) {
            return 0; // the class loader will complain
        }
    }

    private static int bit(final Kind kind) {
        return 1 << kind.ordinal();
    }

    private static String name(final byte[] classBytes) {
        try {
            return new org.objectweb.asm.ClassReader(classBytes).getClassName().replace('/', '.');
        } catch (final RuntimeException e) {
            return "?";
        }
    }
}
