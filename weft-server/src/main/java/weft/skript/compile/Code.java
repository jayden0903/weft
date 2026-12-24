package weft.skript.compile;

import net.minecraft.server.MinecraftServer;
import org.bukkit.event.Event;

/**
 * A trigger of a script as Java code. The classes below this one are made by {@link Writer}; nobody but the trigger holds
 * them, so they go together with the script.
 */
public abstract class Code {

    /** What adding gives if the variable stays as it is, and if only Skript's own way will do. */
    public static final Object SAME = new Object();
    public static final Object OTHER = new Object();

    /** Whether the names of variables in it were made for a server on which their case does not matter. */
    public final boolean insensitive;

    /** For a function that looks at nothing but its arguments, else null. */
    public Answers answers;

    protected Code(final boolean insensitive) {
        this.insensitive = insensitive;
    }

    /** What Skript's Trigger.execute does. */
    public abstract boolean run(Event event);

    /** For the trigger of a function with up to four single parameters: runs it, and gives what it returns or null. */
    public Object call(final Event event, final Object first, final Object second, final Object third, final Object fourth) {
        throw new UnsupportedOperationException();
    }

    /** Whether {@link #call} is there. */
    public boolean callable() {
        return false;
    }

    /** For comparing in one run: whether the parts of {@link Values} are used now. */
    public static boolean moreOn() {
        return weft.skript.SkriptPatches.MORE.on();
    }

    public static boolean isMain() {
        return Thread.currentThread() == MinecraftServer.getServer().serverThread;
    }
}
