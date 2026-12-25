package weft.compat.grim;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * What GrimAC has found in its configuration. For each player who joins, all of its checks ask for their settings twice, on a network thread, and each question went
 * through ten files twice, cutting the key in pieces every time; what is not there, which is most of it, ended as an error. That took about 15 ms per player, in which
 * nobody on this network thread got anything. Here every key is looked for once, until the files are read again.
 */
public final class Settings {

    public static final Switch SWITCH = Grim.part("settings");
    public static final boolean CHECK = Weft.VERIFY;

    /** There is no such setting. */
    public static final Object NOTHING = new Object();
    private static final String ERROR = "Invalid key: ";
    private static final int MOST = 10_000; // keys, if somebody asks for ever new ones

    /** What was made of the files, each with its own object. */
    private final Object[] files;
    private int count;
    private final ConcurrentHashMap<String, Object> found = new ConcurrentHashMap<>();

    public Settings(final int files) {
        this.files = new Object[files];
    }

    /** Before others can see it. */
    public void add(final @Nullable Object file) {
        this.files[this.count++] = file;
    }

    public boolean has(final int at, final @Nullable Object file) {
        return at < this.files.length && this.files[at] == file;
    }

    public boolean ends(final int at) {
        return at == this.files.length;
    }

    public @Nullable Object get(final String key) {
        return this.found.get(key);
    }

    public void put(final String key, final Object value) {
        if (this.found.size() < MOST) {
            this.found.put(key, value);
        }
    }

    public void putNothing(final String key, final IllegalArgumentException error) {
        if ((ERROR + key).equals(error.getMessage())) { // and nothing else went wrong
            this.put(key, NOTHING);
        }
    }

    public static IllegalArgumentException nothing(final String key) {
        return new IllegalArgumentException(ERROR + key);
    }

    public static void check(final String key, final @Nullable Object known, final @Nullable Object now) {
        Verify.check("grim.settings", Objects.equals(known, now), () -> key + " is " + now + ", not " + known);
    }
}
