package weft.skript.code.ch.njol.skript.variables;

import java.io.PrintWriter;
import java.util.concurrent.atomic.AtomicInteger;
import weft.Verify;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.SkriptPatches;
import weft.skript.code.ch.njol.util.NotifyingReference;

/**
 * The file with all variables. Skript writes it as a whole every few minutes and at the end, and means to append each change to it in between. But {@code connect()} closes
 * the file right after it has made the writer for these changes. So every change becomes a line, the line becomes bytes, and the file refuses them with an exception that the
 * writer keeps to itself. All that remains is that the change was counted, for the time when the whole file is due.
 */
public class FlatFileStorage extends VariablesStorage {

    private NotifyingReference<PrintWriter> changesWriter;
    private volatile boolean loaded;
    private AtomicInteger changes;

    /** The writer that has been refused once. Its file does not open again; another connection comes with another writer. */
    @Add
    private volatile PrintWriter weft$closed;

    @Replace
    protected boolean save(final String name, final String type, final byte[] value) {
        if (!SkriptPatches.CLOSED.enabled()) {
            return this.weft$save(name, type, value);
        }
        synchronized (this.connectionLock) {
            if (!Weft.VERIFY && this.weft$counts(type != null)) {
                return true;
            }
            final int before = this.changes.get();
            final boolean result = this.weft$save(name, type, value);
            final PrintWriter writer = this.changesWriter.get();
            final boolean refused = writer != null && writer.checkError();
            if (writer != null && writer == this.weft$closed) {
                final int counted = this.loaded || type != null ? 1 : 0;
                Verify.check("skript.closed", refused && result && this.changes.get() == before + counted, () -> name);
            } else if (refused) {
                this.weft$closed = writer;
            }
            return result;
        }
    }

    private native boolean weft$save(String name, String type, byte[] value);

    /** Counts a change if that is all that would come of it. */
    @Add
    boolean weft$counts(final boolean hasValue) {
        if (Weft.VERIFY || this.weft$closed == null || !SkriptPatches.CLOSED.enabled()) {
            return false;
        }
        synchronized (this.connectionLock) {
            if (this.changesWriter.get() != this.weft$closed) {
                return false;
            }
            if (hasValue || this.loaded) {
                this.changes.incrementAndGet();
            }
            return true;
        }
    }
}
